package com.coldstorage.server.api;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Một HTTP/1.1 request đã parse. Header là chữ thường. */
public final class HttpRequest {

    static final int MAX_HEADER_BYTES = 16 * 1024;
    static final int MAX_BODY_BYTES = 64 * 1024;

    private final String method;
    private final String path;
    private final Map<String, String> query;
    private final Map<String, String> headers;
    private final byte[] body;
    private final boolean http10;

    HttpRequest(String method, String path, Map<String, String> query, Map<String, String> headers,
                byte[] body, boolean http10) {
        this.method = method;
        this.path = path;
        this.query = query;
        this.headers = headers;
        this.body = body;
        this.http10 = http10;
    }

    public String method() {
        return method;
    }

    public String path() {
        return path;
    }

    public String query(String name) {
        return query.get(name);
    }

    public String header(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    public byte[] body() {
        return body;
    }

    public boolean keepAlive() {
        String c = header("connection");
        if (c != null && c.toLowerCase(Locale.ROOT).contains("close")) {
            return false;
        }
        return !http10 || (c != null && c.toLowerCase(Locale.ROOT).contains("keep-alive"));
    }

    /**
     * Đọc một request từ stream. Trả null nếu client đóng kết nối trước khi gửi byte nào.
     * Ném ApiException(400/413) khi request sai định dạng hoặc quá lớn.
     */
    public static HttpRequest read(InputStream in) throws IOException {
        byte[] head = readHead(in);
        if (head == null) {
            return null;
        }
        String text = new String(head, StandardCharsets.ISO_8859_1);
        String[] lines = text.split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length != 3 || !first[2].startsWith("HTTP/1.")) {
            throw ApiException.validation("Request line không hợp lệ");
        }
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) {
                throw ApiException.validation("Header không hợp lệ");
            }
            headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    lines[i].substring(colon + 1).trim());
        }
        if (headers.containsKey("transfer-encoding")) {
            throw new ApiException(400, "VALIDATION_ERROR", "Không hỗ trợ Transfer-Encoding");
        }
        int length = 0;
        String cl = headers.get("content-length");
        if (cl != null) {
            try {
                length = Integer.parseInt(cl);
            } catch (NumberFormatException e) {
                throw ApiException.validation("Content-Length không hợp lệ");
            }
            if (length < 0) {
                throw ApiException.validation("Content-Length không hợp lệ");
            }
            if (length > MAX_BODY_BYTES) {
                throw new ApiException(413, "VALIDATION_ERROR", "Body quá lớn");
            }
        }
        byte[] body = in.readNBytes(length);
        if (body.length < length) {
            throw ApiException.validation("Body bị cắt ngắn");
        }
        String target = first[1];
        String rawQuery = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            rawQuery = target.substring(q + 1);
            target = target.substring(0, q);
        }
        return new HttpRequest(first[0].toUpperCase(Locale.ROOT), decode(target), parseQuery(rawQuery),
                headers, body, first[2].equals("HTTP/1.0"));
    }

    private static byte[] readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0; // đếm khớp \r\n\r\n
        while (true) {
            int b = in.read();
            if (b < 0) {
                if (buf.size() == 0) {
                    return null;
                }
                throw ApiException.validation("Request bị cắt ngắn");
            }
            if (buf.size() >= MAX_HEADER_BYTES) {
                throw new ApiException(413, "VALIDATION_ERROR", "Header quá lớn");
            }
            // Bỏ qua dòng trống thừa trước request line (RFC 7230 3.5)
            if (buf.size() == 0 && (b == '\r' || b == '\n')) {
                continue;
            }
            buf.write(b);
            if ((state == 0 || state == 2) && b == '\r') {
                state++;
            } else if ((state == 1 || state == 3) && b == '\n') {
                state++;
                if (state == 4) {
                    byte[] all = buf.toByteArray();
                    return java.util.Arrays.copyOf(all, all.length - 4);
                }
            } else {
                state = b == '\r' ? 1 : 0;
            }
        }
    }

    static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(decode(k), decode(v));
        }
        return out;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("URL mã hóa không hợp lệ");
        }
    }
}
