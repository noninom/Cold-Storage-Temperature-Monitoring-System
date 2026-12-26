package com.coldstorage.simulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Chạy SensorClient thật với một server giả (ServerSocket cục bộ), không cần mạng ngoài. */
@Timeout(30)
class SensorClientIntegrationTest {

    private record Received(int connection, JsonNode message) {
        String type() {
            return message.path("type").asText();
        }
    }

    /** Server giả nói đúng giao thức: AUTH thì AUTH_ACK, SENSOR_DATA/HEARTBEAT thì ACK. */
    private static final class FakeServer implements AutoCloseable {
        private final ServerSocket server;
        private final ExecutorService pool = Executors.newCachedThreadPool();
        private final ObjectMapper mapper = new ObjectMapper();
        final List<Received> received = new CopyOnWriteArrayList<>();
        final AtomicInteger connections = new AtomicInteger();
        volatile int closeFirstConnectionAfterDataLines = -1;
        volatile boolean fatalErrorOnFirstData;

        FakeServer() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            pool.submit(this::acceptLoop);
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    int number = connections.incrementAndGet();
                    pool.submit(() -> handle(socket, number));
                } catch (IOException e) {
                    return;
                }
            }
        }

        private void handle(Socket socket, int number) {
            int dataLines = 0;
            try (socket;
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    JsonNode message = mapper.readTree(line);
                    received.add(new Received(number, message));
                    String type = message.path("type").asText();
                    String id = message.path("id").asText();
                    switch (type) {
                        case "AUTH" -> send(out, "{\"v\":1,\"type\":\"AUTH_ACK\",\"ts\":\"" + Instant.now()
                                + "\",\"payload\":{\"refId\":\"" + id
                                + "\",\"status\":\"OK\",\"heartbeatIntervalMs\":10000,\"sessionTimeoutMs\":30000}}");
                        case "SENSOR_DATA" -> {
                            dataLines++;
                            if (number == 1 && fatalErrorOnFirstData && dataLines == 1) {
                                send(out, "{\"v\":1,\"type\":\"ERROR\",\"ts\":\"" + Instant.now()
                                        + "\",\"payload\":{\"refId\":\"" + id
                                        + "\",\"code\":\"UNSUPPORTED_VERSION\",\"message\":\"test\",\"fatal\":true}}");
                                return;
                            }
                            send(out, ack(id));
                            if (number == 1 && closeFirstConnectionAfterDataLines > 0
                                    && dataLines >= closeFirstConnectionAfterDataLines) {
                                return;
                            }
                        }
                        default -> send(out, ack(id));
                    }
                }
            } catch (IOException e) {
                // client đóng kết nối: bình thường
            }
        }

        private static String ack(String id) {
            return "{\"v\":1,\"type\":\"ACK\",\"ts\":\"" + Instant.now() + "\",\"payload\":{\"refId\":\"" + id + "\"}}";
        }

        private static void send(BufferedWriter out, String line) throws IOException {
            out.write(line);
            out.write('\n');
            out.flush();
        }

        List<Received> ofType(String type) {
            return received.stream().filter(r -> r.type().equals(type)).toList();
        }

        long count(BooleanSupplierOnReceived predicate) {
            return received.stream().filter(predicate::test).count();
        }

        @Override
        public void close() throws IOException {
            server.close();
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface BooleanSupplierOnReceived {
        boolean test(Received received);
    }

    private ExecutorService executor;
    private FakeServer server;
    private SensorClient client;

    @BeforeEach
    void setUp() throws IOException {
        executor = Executors.newCachedThreadPool();
        server = new FakeServer();
    }

    @AfterEach
    void tearDown() throws IOException {
        if (client != null) {
            client.stop();
        }
        server.close();
        executor.shutdownNow();
    }

    private SensorClient start(long intervalMs) {
        client = new SensorClient("S-001", "demo-token-s001", "127.0.0.1", server.port(), intervalMs, Clock.systemUTC(),
                new ReadingGenerator(ReadingGenerator.FREEZER, new Random(1)), new Backoff(new Random(2)), executor);
        executor.submit(client);
        return client;
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Hết thời gian chờ: " + what);
    }

    @Test
    void authenticatesThenStreamsSensorData() throws Exception {
        SensorClient sensor = start(50);
        await(() -> server.received.size() >= 5, "ít nhất 5 message");
        await(() -> sensor.ackedCount() >= 2, "ACK từ server");

        Received auth = server.received.get(0);
        assertEquals("AUTH", auth.type());
        assertEquals("1", auth.message().get("id").asText());
        assertEquals("S-001", auth.message().get("payload").get("sensorId").asText());
        assertEquals("demo-token-s001", auth.message().get("payload").get("token").asText());

        List<Received> data = server.ofType("SENSOR_DATA");
        assertTrue(data.size() >= 3);
        for (int i = 0; i < 3; i++) {
            JsonNode message = data.get(i).message();
            assertEquals(Integer.toString(i + 2), message.get("id").asText(), "id phải tăng dần sau AUTH");
            assertTrue(message.get("payload").get("temperature").isNumber());
            double temperature = message.get("payload").get("temperature").asDouble();
            assertTrue(temperature > -30 && temperature < 0, "nhiệt độ kho đông: " + temperature);
            Instant.parse(message.get("ts").asText());
        }
        assertEquals(1, server.connections.get());
    }

    @Test
    void reconnectsAfterServerClosesTheConnection() throws Exception {
        server.closeFirstConnectionAfterDataLines = 2;
        SensorClient sensor = start(50);
        await(() -> server.connections.get() >= 2, "kết nối lại lần 2");
        await(() -> sensor.sessionCount() >= 2, "phiên thứ hai AUTH thành công");

        Received secondAuth = server.received.stream()
                .filter(r -> r.connection() == 2 && r.type().equals("AUTH")).findFirst().orElseThrow();
        assertEquals("1", secondAuth.message().get("id").asText(), "id reset về 1 mỗi kết nối");
    }

    @Test
    void reconnectsAfterFatalError() throws Exception {
        server.fatalErrorOnFirstData = true;
        SensorClient sensor = start(50);
        await(() -> server.connections.get() >= 2, "kết nối lại sau lỗi fatal");
        assertTrue(sensor.errorCount() >= 1);
    }

    @Test
    void offlineCommandDropsConnectionThenReconnects() throws Exception {
        SensorClient sensor = start(50);
        await(() -> server.received.size() >= 3, "đã gửi dữ liệu");

        sensor.offline(Duration.ofMillis(1500));
        Thread.sleep(700);
        assertEquals(1, server.connections.get(), "đang offline thì không được kết nối lại");
        await(() -> server.connections.get() >= 2, "kết nối lại sau khi hết offline");
    }

    @Test
    void badRangeMessageIsSentExactlyOnce() throws Exception {
        SensorClient sensor = start(50);
        await(() -> server.received.size() >= 3, "đã gửi dữ liệu");

        sensor.bad(BadKind.RANGE);
        await(() -> server.count(r -> r.type().equals("SENSOR_DATA")
                && r.message().path("payload").path("temperature").asDouble() == 75.0) >= 1, "message sai tới server");
        Thread.sleep(400);
        assertEquals(1, server.count(r -> r.type().equals("SENSOR_DATA")
                && r.message().path("payload").path("temperature").asDouble() == 75.0));
    }

    @Test
    void silentModeStopsSendingButKeepsTheConnection() throws Exception {
        SensorClient sensor = start(50);
        await(() -> server.received.size() >= 3, "đã gửi dữ liệu");

        sensor.silent(Duration.ofMillis(1200));
        Thread.sleep(250);
        int before = server.received.size();
        Thread.sleep(500);
        assertEquals(before, server.received.size(), "đang im lặng mà vẫn gửi");
        await(() -> server.received.size() > before, "gửi lại sau khi hết im lặng");
        assertEquals(1, server.connections.get(), "im lặng không được ngắt kết nối");
    }

    @Test
    void describeReportsStateAndCounters() throws Exception {
        SensorClient sensor = start(50);
        await(() -> sensor.ackedCount() >= 1, "ACK đầu tiên");
        String line = sensor.describe();
        assertTrue(line.contains("S-001"));
        assertTrue(line.contains("ONLINE"));
    }
}
