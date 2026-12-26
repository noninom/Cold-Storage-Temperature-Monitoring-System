package com.coldstorage.server.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class HttpAndFrameTest {

    private static HttpRequest parse(String raw) throws IOException {
        return HttpRequest.read(new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void parsesRequestLineQueryHeadersAndBody() throws IOException {
        HttpRequest r = parse("POST /api/v1/alerts?status=ACTIVE%2CRESOLVED&from=2026-12-21T08:00:00%2B07:00&x=a+b HTTP/1.1\r\n"
                + "Host: x\r\nContent-Length: 5\r\nAUTHORIZATION: Bearer abc\r\n\r\nhello");
        assertEquals("POST", r.method());
        assertEquals("/api/v1/alerts", r.path());
        assertEquals("ACTIVE,RESOLVED", r.query("status"));
        assertEquals("2026-12-21T08:00:00+07:00", r.query("from"));
        assertEquals("a+b", r.query("x"));
        assertEquals("Bearer abc", r.header("authorization"));
        assertEquals("hello", new String(r.body(), StandardCharsets.UTF_8));
        assertTrue(r.keepAlive());
    }

    @Test
    void keepAliveRules() throws IOException {
        assertFalse(parse("GET / HTTP/1.1\r\nConnection: close\r\n\r\n").keepAlive());
        assertFalse(parse("GET / HTTP/1.0\r\n\r\n").keepAlive());
        assertTrue(parse("GET / HTTP/1.0\r\nConnection: keep-alive\r\n\r\n").keepAlive());
    }

    @Test
    void readsTwoPipelinedRequestsAndThenEof() throws IOException {
        ByteArrayInputStream in = new ByteArrayInputStream(
                ("GET /a HTTP/1.1\r\n\r\nPOST /b HTTP/1.1\r\nContent-Length: 2\r\n\r\nhi").getBytes(StandardCharsets.UTF_8));
        assertEquals("/a", HttpRequest.read(in).path());
        HttpRequest b = HttpRequest.read(in);
        assertEquals("/b", b.path());
        assertEquals("hi", new String(b.body(), StandardCharsets.UTF_8));
        assertNull(HttpRequest.read(in));
    }

    @Test
    void rejectsBadRequests() {
        assertThrows(ApiException.class, () -> parse("NONSENSE\r\n\r\n"));
        assertThrows(ApiException.class, () -> parse("GET / HTTP/1.1\r\nbadheader\r\n\r\n"));
        assertThrows(ApiException.class, () -> parse("GET / HTTP/1.1\r\nContent-Length: abc\r\n\r\n"));
        assertThrows(ApiException.class, () -> parse("GET / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"));
        assertThrows(ApiException.class, () -> parse("POST / HTTP/1.1\r\nContent-Length: 10\r\n\r\nshort"));
        assertThrows(ApiException.class, () -> parse("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"));
        assertThrows(ApiException.class, () -> parse("GET /%zz HTTP/1.1\r\n\r\n"));
        ApiException big = assertThrows(ApiException.class,
                () -> parse("POST / HTTP/1.1\r\nContent-Length: 70000\r\n\r\n"));
        assertEquals(413, big.status());
        ApiException head = assertThrows(ApiException.class,
                () -> parse("GET / HTTP/1.1\r\nX: " + "a".repeat(20000) + "\r\n\r\n"));
        assertEquals(413, head.status());
        assertThrows(ApiException.class, () -> parse("GET / HTTP/1.1\r\nHost: x")); // bị cắt
    }

    @Test
    void acceptKeyMatchesRfc6455Example() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocketFrames.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="));
    }

    @Test
    void encodesShortMediumAndLongFrames() {
        byte[] s = WebSocketFrames.encode(WebSocketFrames.OP_TEXT, "hi".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(new byte[] {(byte) 0x81, 2, 'h', 'i'}, s);
        byte[] m = WebSocketFrames.encode(WebSocketFrames.OP_TEXT, new byte[300]);
        assertEquals(0x81, m[0] & 0xFF);
        assertEquals(126, m[1]);
        assertEquals(300, ((m[2] & 0xFF) << 8) | (m[3] & 0xFF));
        assertEquals(304, m.length);
        byte[] l = WebSocketFrames.encode(WebSocketFrames.OP_TEXT, new byte[70000]);
        assertEquals(127, l[1]);
        long len = 0;
        for (int i = 2; i < 10; i++) {
            len = (len << 8) | (l[i] & 0xFF);
        }
        assertEquals(70000, len);
        byte[] c = WebSocketFrames.closeFrame(4401, "unauthorized");
        assertEquals(0x88, c[0] & 0xFF);
        assertEquals(4401, ((c[2] & 0xFF) << 8) | (c[3] & 0xFF));
    }

    private static byte[] clientFrame(int opcode, boolean fin, boolean masked, byte[] payload) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write((fin ? 0x80 : 0) | opcode);
        int mbit = masked ? 0x80 : 0;
        if (payload.length < 126) {
            o.write(mbit | payload.length);
        } else {
            o.write(mbit | 126);
            o.write(payload.length >>> 8);
            o.write(payload.length & 0xFF);
        }
        byte[] key = {1, 2, 3, 4};
        if (masked) {
            o.writeBytes(key);
        }
        for (int i = 0; i < payload.length; i++) {
            o.write(masked ? payload[i] ^ key[i & 3] : payload[i]);
        }
        return o.toByteArray();
    }

    @Test
    void decodesMaskedClientFrames() throws IOException {
        byte[] text = "{\"action\":\"ping\"}".getBytes(StandardCharsets.UTF_8);
        WebSocketFrames.Frame f = WebSocketFrames.read(new ByteArrayInputStream(clientFrame(1, true, true, text)));
        assertEquals(1, f.opcode());
        assertTrue(f.fin());
        assertArrayEquals(text, f.payload());
        byte[] big = new byte[500];
        java.util.Arrays.fill(big, (byte) 'x');
        assertArrayEquals(big, WebSocketFrames.read(new ByteArrayInputStream(clientFrame(1, true, true, big))).payload());
    }

    @Test
    void rejectsInvalidClientFrames() {
        WebSocketFrames.ProtocolError unmasked = assertThrows(WebSocketFrames.ProtocolError.class,
                () -> WebSocketFrames.read(new ByteArrayInputStream(clientFrame(1, true, false, new byte[2]))));
        assertEquals(1002, unmasked.closeCode);
        WebSocketFrames.ProtocolError fragCtl = assertThrows(WebSocketFrames.ProtocolError.class,
                () -> WebSocketFrames.read(new ByteArrayInputStream(clientFrame(9, false, true, new byte[0]))));
        assertEquals(1002, fragCtl.closeCode);
        byte[] huge = {(byte) 0x81, (byte) (0x80 | 127), 0, 0, 0, 0, 0, 2, 0, 0, 1, 2, 3, 4};
        WebSocketFrames.ProtocolError tooBig = assertThrows(WebSocketFrames.ProtocolError.class,
                () -> WebSocketFrames.read(new ByteArrayInputStream(huge)));
        assertEquals(1009, tooBig.closeCode);
        byte[] rsv = {(byte) 0xC1, (byte) 0x80, 1, 2, 3, 4};
        assertThrows(WebSocketFrames.ProtocolError.class, () -> WebSocketFrames.read(new ByteArrayInputStream(rsv)));
        assertThrows(EOFException.class, () -> WebSocketFrames.read(new ByteArrayInputStream(new byte[0])));
        byte[] truncated = clientFrame(1, true, true, new byte[10]);
        assertThrows(EOFException.class, () -> WebSocketFrames.read(
                new ByteArrayInputStream(java.util.Arrays.copyOf(truncated, truncated.length - 3))));
    }
}
