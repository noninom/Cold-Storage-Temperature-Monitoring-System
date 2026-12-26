package com.coldstorage.server.api;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Máy chủ HTTP/1.1 + WebSocket cho dashboard (cổng HTTP_PORT, mặc định 8080), viết trên ServerSocket.
 * REST: /api/v1/... ; WebSocket: /ws?token=... (docs/API.md).
 *
 * <p>Cách dùng từ ServerApplication (sau khi Flyway chạy xong):
 * <pre>
 * ApiServer api = new ApiServer(ApiConfig.fromEnv(), dataSource, new BcryptPasswordVerifier(), Clock.systemUTC());
 * api.start();
 * EventPublisher events = api.events();   // đưa cho TCP/Alert để phát reading.new, sensor.status, alert.*
 * api.onThresholdChanged(sensorId -> thresholdCache.reload(sensorId));
 * </pre>
 */
public final class ApiServer implements AutoCloseable {

    static final Logger LOG = LoggerFactory.getLogger(ApiServer.class);
    private static final Pattern DEV_ORIGIN = Pattern.compile("^http://(localhost|127\\.0\\.0\\.1)(:\\d+)?$");
    private static final int IDLE_TIMEOUT_MS = 30_000;

    private final ApiConfig config;
    private final ApiRepository repository;
    private final WebSocketHub hub;
    private final RestController controller;
    private final ExecutorService pool;
    private volatile ServerSocket serverSocket;
    private volatile boolean running;
    private final java.util.Set<Socket> open = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public ApiServer(ApiConfig config, DataSource dataSource, PasswordVerifier passwords, Clock clock) {
        this.config = config;
        this.repository = new ApiRepository(dataSource);
        JwtCodec jwt = new JwtCodec(config.jwtSecret(), config.tokenTtl(), clock);
        this.hub = new WebSocketHub(jwt, clock);
        this.controller = new RestController(repository, jwt, passwords, hub, clock);
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "api-conn-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** Cổng phát sự kiện realtime cho phần TCP/Alert của server. */
    public EventPublisher events() {
        return hub;
    }

    /** Truy vấn dùng chung, ví dụ {@code findAlert(id)} để dựng payload alert.raised. */
    public ApiRepository repository() {
        return repository;
    }

    /** Được gọi sau khi PUT /sensors/{id}/threshold thành công, để Alert Engine nạp lại ngưỡng. */
    public void onThresholdChanged(Consumer<String> listener) {
        controller.onThresholdChanged(listener);
    }

    public int webSocketClients() {
        return hub.clientCount();
    }

    /** Cổng thực tế đang lắng nghe (hữu ích khi cấu hình port = 0 trong test). */
    public int port() {
        ServerSocket s = serverSocket;
        return s == null ? -1 : s.getLocalPort();
    }

    public void start() throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName(config.bindHost()), config.port()));
        serverSocket = ss;
        running = true;
        Thread acceptor = new Thread(this::acceptLoop, "api-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
        LOG.info("REST/WebSocket lắng nghe tại {}:{}", config.bindHost(), ss.getLocalPort());
    }

    @Override
    public void close() {
        running = false;
        hub.closeAll();
        try {
            ServerSocket ss = serverSocket;
            if (ss != null) {
                ss.close();
            }
        } catch (IOException ignored) {
            // đóng khi tắt
        }
        for (Socket s : open) {
            try {
                s.close(); // đánh thức các kết nối keep-alive đang chờ request
            } catch (IOException ignored) {
                // đã đóng
            }
        }
        pool.shutdown();
        try {
            pool.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = serverSocket.accept();
                pool.execute(() -> serve(s));
            } catch (IOException e) {
                if (running) {
                    LOG.warn("accept lỗi: {}", e.toString());
                }
            } catch (RuntimeException e) {
                if (running) {
                    LOG.warn("Không nhận thêm kết nối: {}", e.toString());
                }
            }
        }
    }

    private void serve(Socket socket) {
        open.add(socket);
        try (socket) {
            socket.setSoTimeout(IDLE_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            while (running) {
                HttpRequest req;
                try {
                    req = HttpRequest.read(in);
                } catch (ApiException e) {
                    write(out, null, e.status(), errorBody(e.code(), e.getMessage()), false);
                    return;
                }
                if (req == null) {
                    return;
                }
                if (req.path().equals("/ws")) {
                    try {
                        hub.serve(req, socket, in, out);
                    } catch (ApiException e) {
                        write(out, req, e.status(), errorBody(e.code(), e.getMessage()), false);
                    }
                    return;
                }
                boolean keep = respond(req, out);
                if (!keep) {
                    return;
                }
            }
        } catch (SocketTimeoutException e) {
            // kết nối keep-alive rảnh quá lâu: đóng
        } catch (IOException e) {
            LOG.debug("Kết nối HTTP kết thúc: {}", e.toString());
        } catch (RuntimeException e) {
            LOG.warn("Lỗi không mong đợi khi phục vụ kết nối", e);
        } finally {
            open.remove(socket);
        }
    }

    /** Xử lý một request thường; trả true nếu giữ kết nối. */
    private boolean respond(HttpRequest req, OutputStream out) throws IOException {
        boolean keep = req.keepAlive();
        if (req.method().equals("OPTIONS")) {
            write(out, req, 204, null, keep);
            return keep;
        }
        int status;
        Object body;
        try {
            RestController.Result r = controller.handle(req);
            status = r.status();
            body = r.body();
        } catch (ApiException e) {
            status = e.status();
            body = errorBody(e.code(), e.getMessage());
        } catch (SQLException e) {
            LOG.error("Lỗi DB khi xử lý {} {}", req.method(), req.path(), e);
            status = 500;
            body = errorBody("INTERNAL_ERROR", "Lỗi cơ sở dữ liệu");
        } catch (RuntimeException e) {
            LOG.error("Lỗi khi xử lý {} {}", req.method(), req.path(), e);
            status = 500;
            body = errorBody("INTERNAL_ERROR", "Lỗi server");
        }
        write(out, req, status, body, keep);
        return keep;
    }

    private static Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", err);
        return m;
    }

    private void write(OutputStream out, HttpRequest req, int status, Object body, boolean keep) throws IOException {
        byte[] payload = body == null ? new byte[0] : RestController.MAPPER.writeValueAsBytes(body);
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        if (body != null) {
            h.append("Content-Type: application/json; charset=utf-8\r\n");
        }
        h.append("Content-Length: ").append(payload.length).append("\r\n");
        String origin = req == null ? null : req.header("origin");
        if (origin != null && DEV_ORIGIN.matcher(origin).matches()) {
            h.append("Access-Control-Allow-Origin: ").append(origin).append("\r\n");
            h.append("Vary: Origin\r\n");
            h.append("Access-Control-Allow-Headers: Authorization, Content-Type\r\n");
            h.append("Access-Control-Allow-Methods: GET, POST, PUT, OPTIONS\r\n");
        }
        h.append("Connection: ").append(keep ? "keep-alive" : "close").append("\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(payload);
        out.flush();
    }

    private static String reason(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 204 -> "No Content";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 413 -> "Payload Too Large";
            default -> "Internal Server Error";
        };
    }
}
