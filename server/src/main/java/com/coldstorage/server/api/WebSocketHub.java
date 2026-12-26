package com.coldstorage.server.api;

import com.coldstorage.server.auth.AuthException;
import com.coldstorage.server.auth.AuthService;
import com.coldstorage.server.realtime.RealtimePublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WebSocket /ws?token=<jwt>. Mỗi client có hàng đợi gửi riêng và một thread ghi riêng,
 * nên {@link #publish} không bao giờ bị chặn bởi client chậm; client đầy hàng đợi sẽ bị ngắt.
 */
public final class WebSocketHub implements RealtimePublisher {

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketHub.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int QUEUE_CAPACITY = 256;
    /** Client ping mỗi 25s; quá 90s không có gì thì coi như chết. */
    static final int READ_TIMEOUT_MS = 90_000;
    static final int CLOSE_UNAUTHORIZED = 4401;

    private final AuthService auth;
    private final Clock clock;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();

    public WebSocketHub(AuthService auth, Clock clock) {
        this.auth = auth;
        this.clock = clock;
    }

    public int clientCount() {
        return clients.size();
    }

    @Override
    public void publish(String event, Object data) {
        try {
            byte[] frame = WebSocketFrames.encode(WebSocketFrames.OP_TEXT, json(event, data));
            for (Client c : clients) {
                c.enqueue(new Outgoing(frame, false));
            }
        } catch (RuntimeException e) {
            LOG.warn("Không phát được sự kiện {}", event, e);
        }
    }

    public void closeAll() {
        for (Client c : clients) {
            c.enqueue(new Outgoing(WebSocketFrames.closeFrame(1001, "server shutting down"), true));
        }
    }

    private byte[] json(String event, Object data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        m.put("ts", clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
        m.put("data", data == null ? Map.of() : data);
        try {
            return MAPPER.writeValueAsBytes(m);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Nâng cấp kết nối HTTP thành WebSocket và phục vụ cho đến khi đóng. Chạy trên thread của kết nối.
     * Token sai: bắt tay xong rồi đóng với mã 4401 (trình duyệt không đọc được mã HTTP khi mở WebSocket).
     */
    void serve(HttpRequest req, Socket socket, InputStream in, OutputStream out) throws IOException {
        String key = req.header("sec-websocket-key");
        String upgrade = req.header("upgrade");
        String version = req.header("sec-websocket-version");
        if (key == null || upgrade == null || !upgrade.equalsIgnoreCase("websocket") || !"13".equals(version)) {
            throw ApiException.validation("Yêu cầu WebSocket không hợp lệ");
        }
        String handshake = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + WebSocketFrames.acceptKey(key) + "\r\n\r\n";
        out.write(handshake.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        AuthUser user;
        try {
            user = RestController.toAuthUser(auth.verifyToken(req.query("token")));
        } catch (AuthException e) {
            boolean unauthorized = e.getStatusCode() == 401;
            out.write(unauthorized
                    ? WebSocketFrames.closeFrame(CLOSE_UNAUTHORIZED, "unauthorized")
                    : WebSocketFrames.closeFrame(1011, "internal error"));
            out.flush();
            return;
        }
        socket.setSoTimeout(READ_TIMEOUT_MS);
        Client client = new Client(socket, out);
        clients.add(client);
        Thread writer = new Thread(client::writeLoop, "ws-writer-" + user.username());
        writer.setDaemon(true);
        writer.start();
        LOG.info("WebSocket kết nối: user={} (tổng {})", user.username(), clients.size());
        try {
            readLoop(client, in);
        } finally {
            clients.remove(client);
            client.enqueue(new Outgoing(new byte[0], true)); // đánh thức writer để thoát
            client.awaitWriter(); // để khung close kịp gửi đi trước khi socket bị đóng
            LOG.info("WebSocket ngắt: user={} (còn {})", user.username(), clients.size());
        }
    }

    private void readLoop(Client client, InputStream in) {
        ByteArrayOutputStream fragments = null;
        try {
            while (!client.closed) {
                WebSocketFrames.Frame f = WebSocketFrames.read(in);
                switch (f.opcode()) {
                    case WebSocketFrames.OP_PING ->
                            client.enqueue(new Outgoing(WebSocketFrames.encode(WebSocketFrames.OP_PONG, f.payload()), false));
                    case WebSocketFrames.OP_PONG -> { }
                    case WebSocketFrames.OP_CLOSE -> {
                        client.enqueue(new Outgoing(WebSocketFrames.closeFrame(1000, ""), true));
                        return;
                    }
                    case WebSocketFrames.OP_TEXT, WebSocketFrames.OP_BINARY, WebSocketFrames.OP_CONT -> {
                        if (f.opcode() != WebSocketFrames.OP_CONT) {
                            fragments = f.opcode() == WebSocketFrames.OP_TEXT ? new ByteArrayOutputStream() : null;
                        } else if (fragments == null) {
                            continue; // phần tiếp theo của khung nhị phân/không rõ: bỏ qua
                        }
                        if (fragments != null) {
                            fragments.writeBytes(f.payload());
                            if (fragments.size() > WebSocketFrames.MAX_PAYLOAD) {
                                throw new WebSocketFrames.ProtocolError(1009, "Message quá lớn");
                            }
                            if (f.fin()) {
                                handleText(client, fragments.toString(StandardCharsets.UTF_8));
                                fragments = null;
                            }
                        }
                    }
                    default -> throw new WebSocketFrames.ProtocolError(1002, "Opcode không hợp lệ");
                }
            }
        } catch (WebSocketFrames.ProtocolError e) {
            client.enqueue(new Outgoing(WebSocketFrames.closeFrame(e.closeCode, "protocol error"), true));
        } catch (SocketTimeoutException e) {
            client.enqueue(new Outgoing(WebSocketFrames.closeFrame(1001, "idle timeout"), true));
        } catch (EOFException e) {
            // client đóng TCP
        } catch (IOException e) {
            LOG.debug("WebSocket lỗi đọc: {}", e.toString());
        }
    }

    private void handleText(Client client, String text) {
        try {
            String action = MAPPER.readTree(text).path("action").asText("");
            if (action.equals("ping")) {
                client.enqueue(new Outgoing(WebSocketFrames.encode(WebSocketFrames.OP_TEXT,
                        json("pong", Map.of())), false));
            }
        } catch (IOException e) {
            // JSON sai: bỏ qua, không đóng kết nối
        }
    }

    private record Outgoing(byte[] bytes, boolean closeAfter) { }

    private final class Client {
        private final Socket socket;
        private final OutputStream out;
        private final BlockingQueue<Outgoing> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
        private final java.util.concurrent.CountDownLatch writerDone = new java.util.concurrent.CountDownLatch(1);
        volatile boolean closed;

        void awaitWriter() {
            try {
                writerDone.await(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        Client(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        void enqueue(Outgoing o) {
            if (closed) {
                return;
            }
            if (!queue.offer(o)) {
                LOG.warn("Client WebSocket chậm, ngắt kết nối");
                closed = true;
                clients.remove(this);
                closeSocket();
            }
        }

        void writeLoop() {
            try {
                while (true) {
                    Outgoing o = queue.take();
                    if (o.bytes().length > 0) {
                        out.write(o.bytes());
                        out.flush();
                    }
                    if (o.closeAfter()) {
                        break;
                    }
                }
            } catch (IOException | InterruptedException e) {
                // bỏ qua: sẽ đóng bên dưới
            } finally {
                closed = true;
                clients.remove(this);
                closeSocket();
                writerDone.countDown();
            }
        }

        private void closeSocket() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // đã đóng
            }
        }
    }
}
