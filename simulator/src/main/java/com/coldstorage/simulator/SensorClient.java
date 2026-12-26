package com.coldstorage.simulator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Một sensor giả lập: một kết nối TCP, vòng đời AUTH, SENSOR_DATA/HEARTBEAT, tự kết nối lại theo backoff.
 * Chạy bằng run() trong một luồng riêng; mỗi kết nối có thêm một tác vụ đọc phản hồi của server.
 */
public final class SensorClient implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(SensorClient.class);

    static final int CONNECT_TIMEOUT_MS = 5_000;
    static final long AUTH_TIMEOUT_MS = 5_000;
    static final int DEFAULT_HEARTBEAT_MS = 10_000;

    private final String sensorId;
    private final String token;
    private final String host;
    private final int port;
    private final long intervalMs;
    private final Clock clock;
    private final ReadingGenerator generator;
    private final Backoff backoff;
    private final ExecutorService executor;
    private final MessageFactory messages = new MessageFactory();
    private final ObjectMapper mapper = new ObjectMapper();

    private volatile boolean running = true;
    private volatile Instant offlineUntil = Instant.EPOCH;
    private volatile Instant silentUntil = Instant.EPOCH;
    private final AtomicReference<BadKind> pendingBad = new AtomicReference<>();
    private volatile Connection current;
    private volatile String state = "IDLE";
    private volatile double lastTemperature = Double.NaN;
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong acked = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong sessions = new AtomicLong();

    public SensorClient(String sensorId, String token, String host, int port, long intervalMs, Clock clock,
                        ReadingGenerator generator, Backoff backoff, ExecutorService executor) {
        this.sensorId = sensorId;
        this.token = token;
        this.host = host;
        this.port = port;
        this.intervalMs = intervalMs;
        this.clock = clock;
        this.generator = generator;
        this.backoff = backoff;
        this.executor = executor;
    }

    public String sensorId() {
        return sensorId;
    }

    // ------------------------------------------------------------------ gây lỗi (gọi từ console)

    /** Tăng nhiệt độ thêm deltaC trong khoảng thời gian duration. */
    public void heat(double deltaC, Duration duration) {
        generator.heat(deltaC, now().plus(duration));
    }

    /** Số đo kế tiếp nhảy vọt thêm deltaC (một lần). */
    public void spike(double deltaC) {
        generator.spike(deltaC);
    }

    /** Ngắt kết nối và nằm im trong duration, sau đó kết nối lại ngay. */
    public void offline(Duration duration) {
        offlineUntil = now().plus(duration);
        Connection connection = current;
        if (connection != null) {
            connection.close();
        }
    }

    /** Giữ kết nối nhưng không gửi gì trong duration (server sẽ timeout nếu quá 30 giây). */
    public void silent(Duration duration) {
        silentUntil = now().plus(duration);
    }

    /** Message kế tiếp là message sai theo kind (chỉ một lần). */
    public void bad(BadKind kind) {
        pendingBad.set(kind);
    }

    public void stop() {
        running = false;
        Connection connection = current;
        if (connection != null) {
            connection.close();
        }
    }

    public String describe() {
        String temperature = Double.isNaN(lastTemperature) ? "-" : String.format("%.2f", lastTemperature);
        return String.format("%-6s %-11s temp=%-8s sent=%-6d ack=%-6d err=%-4d sessions=%d",
                sensorId, state, temperature, sent.get(), acked.get(), errors.get(), sessions.get());
    }

    // ------------------------------------------------------------------ truy cập cho test

    ReadingGenerator generator() {
        return generator;
    }

    Instant offlineUntil() {
        return offlineUntil;
    }

    Instant silentUntil() {
        return silentUntil;
    }

    BadKind pendingBad() {
        return pendingBad.get();
    }

    long sentCount() {
        return sent.get();
    }

    long ackedCount() {
        return acked.get();
    }

    long errorCount() {
        return errors.get();
    }

    long sessionCount() {
        return sessions.get();
    }

    // ------------------------------------------------------------------ vòng đời

    @Override
    public void run() {
        while (running) {
            try {
                Instant now = now();
                if (now.isBefore(offlineUntil)) {
                    state = "OFFLINE";
                    sleep(Duration.between(now, offlineUntil).toMillis());
                    continue;
                }
                runSession();
                if (!running) {
                    break;
                }
                if (now().isBefore(offlineUntil)) {
                    continue;
                }
                long delay = backoff.nextDelayMs();
                state = "BACKOFF";
                LOG.info("[{}] Reconnecting in {} ms", sensorId, delay);
                sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        state = "STOPPED";
    }

    private void runSession() throws InterruptedException {
        state = "CONNECTING";
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
        } catch (IOException e) {
            LOG.warn("[{}] Cannot connect to {}:{} ({})", sensorId, host, port, e.toString());
            closeQuietly(socket);
            return;
        }

        Connection connection;
        try {
            connection = new Connection(socket);
        } catch (IOException e) {
            closeQuietly(socket);
            return;
        }
        current = connection;
        LOG.info("[{}] Connected to {}:{}", sensorId, host, port);

        try {
            executor.submit(() -> readLoop(connection));
        } catch (RejectedExecutionException e) {
            connection.close();
            return;
        }

        try {
            connection.send(messages.auth(connection.nextId(), now(), sensorId, token));
            int heartbeatMs = connection.authAck.get(AUTH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            backoff.reset();
            sessions.incrementAndGet();
            state = "ONLINE";
            LOG.info("[{}] AUTH succeeded, heartbeat interval {} ms", sensorId, heartbeatMs);
            streamData(connection, heartbeatMs);
        } catch (TimeoutException e) {
            LOG.warn("[{}] No AUTH_ACK within {} ms", sensorId, AUTH_TIMEOUT_MS);
        } catch (ExecutionException e) {
            LOG.warn("[{}] AUTH failed: {}", sensorId, e.getCause() == null ? e : e.getCause().getMessage());
        } catch (IOException e) {
            LOG.warn("[{}] Send failed: {}", sensorId, e.toString());
        } finally {
            connection.close();
            if (current == connection) {
                current = null;
            }
            LOG.info("[{}] Disconnected", sensorId);
        }
    }

    private void streamData(Connection connection, int heartbeatMs) throws IOException, InterruptedException {
        long heartbeatNanos = TimeUnit.MILLISECONDS.toNanos(heartbeatMs);
        long intervalNanos = TimeUnit.MILLISECONDS.toNanos(intervalMs);
        long tickMs = Math.min(intervalMs, Math.max(100, heartbeatMs / 2));
        long nextDataAt = System.nanoTime();

        while (running && !connection.closed) {
            Instant now = now();
            if (now.isBefore(offlineUntil)) {
                LOG.info("[{}] Offline mode, dropping the connection", sensorId);
                return;
            }
            if (!now.isBefore(silentUntil)) {
                long nanoNow = System.nanoTime();
                if (nanoNow - nextDataAt >= 0) {
                    sendData(connection, now);
                    nextDataAt = nanoNow + intervalNanos;
                } else if (nanoNow - connection.lastWriteNanos >= heartbeatNanos) {
                    connection.send(messages.heartbeat(connection.nextId(), now));
                    sent.incrementAndGet();
                }
            }
            sleep(tickMs);
        }
    }

    private void sendData(Connection connection, Instant now) throws IOException {
        BadKind bad = pendingBad.getAndSet(null);
        Reading reading = generator.next(now);
        lastTemperature = reading.temperature();
        if (bad != null) {
            LOG.info("[{}] Sending a bad message of kind {}", sensorId, bad);
            connection.send(messages.bad(bad, connection.nextId(), now, reading));
        } else {
            connection.send(messages.sensorData(connection.nextId(), now, reading));
        }
        sent.incrementAndGet();
    }

    private void readLoop(Connection connection) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(connection.socket.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (!connection.closed && (line = reader.readLine()) != null) {
                handleServerLine(connection, line);
            }
        } catch (IOException e) {
            if (!connection.closed) {
                LOG.debug("[{}] Reading from the server failed: {}", sensorId, e.toString());
            }
        } finally {
            connection.authAck.completeExceptionally(new IOException("Connection closed before AUTH_ACK"));
            connection.close();
        }
    }

    private void handleServerLine(Connection connection, String line) {
        JsonNode root;
        try {
            root = mapper.readTree(line);
        } catch (JsonProcessingException e) {
            LOG.warn("[{}] Server sent a non-JSON line: {}", sensorId, line);
            return;
        }
        String type = root.path("type").asText("");
        JsonNode payload = root.path("payload");
        switch (type) {
            case "AUTH_ACK" -> connection.authAck.complete(payload.path("heartbeatIntervalMs").asInt(DEFAULT_HEARTBEAT_MS));
            case "ACK" -> acked.incrementAndGet();
            case "ERROR" -> {
                errors.incrementAndGet();
                String code = payload.path("code").asText("?");
                boolean fatal = payload.path("fatal").asBoolean(false);
                LOG.warn("[{}] Server replied ERROR {} (fatal={}): {}", sensorId, code, fatal, payload.path("message").asText(""));
                connection.authAck.completeExceptionally(new IOException("Server replied with error " + code));
                if (fatal) {
                    connection.close();
                }
            }
            default -> LOG.debug("[{}] Ignoring message type {}", sensorId, type);
        }
    }

    private Instant now() {
        return clock.instant();
    }

    private static void sleep(long millis) throws InterruptedException {
        if (millis > 0) {
            Thread.sleep(millis);
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // không cần xử lý
        }
    }

    /** Một kết nối TCP: ghi tuần tự (đồng bộ), id tăng dần bắt đầu từ 1 mỗi kết nối. */
    private static final class Connection {
        final Socket socket;
        final BufferedWriter writer;
        final AtomicLong nextId = new AtomicLong(1);
        final CompletableFuture<Integer> authAck = new CompletableFuture<>();
        volatile boolean closed;
        volatile long lastWriteNanos = System.nanoTime();

        Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        long nextId() {
            return nextId.getAndIncrement();
        }

        synchronized void send(String line) throws IOException {
            if (closed) {
                throw new IOException("Connection is closed");
            }
            try {
                writer.write(line);
                writer.write('\n');
                writer.flush();
            } catch (IOException e) {
                close();
                throw e;
            }
            lastWriteNanos = System.nanoTime();
        }

        void close() {
            closed = true;
            closeQuietly(socket);
        }
    }
}
