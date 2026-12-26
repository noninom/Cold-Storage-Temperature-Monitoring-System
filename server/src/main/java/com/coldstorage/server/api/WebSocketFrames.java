package com.coldstorage.server.api;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/** Mã hóa/giải mã khung WebSocket (RFC 6455) ở mức tối thiểu cần cho dashboard. */
final class WebSocketFrames {

    static final int OP_CONT = 0x0;
    static final int OP_TEXT = 0x1;
    static final int OP_BINARY = 0x2;
    static final int OP_CLOSE = 0x8;
    static final int OP_PING = 0x9;
    static final int OP_PONG = 0xA;
    static final int MAX_PAYLOAD = 64 * 1024;

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private WebSocketFrames() {
    }

    /** Một khung đã giải mã (payload đã bỏ mask). */
    record Frame(boolean fin, int opcode, byte[] payload) { }

    /** Lỗi giao thức WebSocket kèm mã đóng (1002 protocol error, 1009 too big). */
    static final class ProtocolError extends IOException {
        private static final long serialVersionUID = 1L;
        final int closeCode;

        ProtocolError(int closeCode, String message) {
            super(message);
            this.closeCode = closeCode;
        }
    }

    static String acceptKey(String clientKey) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            return Base64.getEncoder().encodeToString(
                    sha1.digest((clientKey + GUID).getBytes(StandardCharsets.ISO_8859_1)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Khung server → client (không mask). */
    static byte[] encode(int opcode, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(payload.length + 10);
        out.write(0x80 | opcode);
        if (payload.length < 126) {
            out.write(payload.length);
        } else if (payload.length <= 0xFFFF) {
            out.write(126);
            out.write(payload.length >>> 8);
            out.write(payload.length & 0xFF);
        } else {
            out.write(127);
            long len = payload.length;
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) (len >>> shift) & 0xFF);
            }
        }
        out.writeBytes(payload);
        return out.toByteArray();
    }

    static byte[] closeFrame(int code, String reason) {
        byte[] r = reason.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[2 + r.length];
        p[0] = (byte) (code >>> 8);
        p[1] = (byte) code;
        System.arraycopy(r, 0, p, 2, r.length);
        return encode(OP_CLOSE, p);
    }

    /** Đọc một khung client → server. Client bắt buộc phải mask. */
    static Frame read(InputStream in) throws IOException {
        int b0 = in.read();
        if (b0 < 0) {
            throw new EOFException();
        }
        int b1 = readByte(in);
        boolean fin = (b0 & 0x80) != 0;
        if ((b0 & 0x70) != 0) {
            throw new ProtocolError(1002, "RSV bit không được hỗ trợ");
        }
        int opcode = b0 & 0x0F;
        if ((b1 & 0x80) == 0) {
            throw new ProtocolError(1002, "Khung từ client phải được mask");
        }
        long len = b1 & 0x7F;
        if (len == 126) {
            len = (readByte(in) << 8) | readByte(in);
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | readByte(in);
            }
            if (len < 0) {
                throw new ProtocolError(1002, "Độ dài không hợp lệ");
            }
        }
        if (opcode >= 0x8 && (len > 125 || !fin)) {
            throw new ProtocolError(1002, "Control frame không hợp lệ");
        }
        if (len > MAX_PAYLOAD) {
            throw new ProtocolError(1009, "Payload quá lớn");
        }
        byte[] mask = in.readNBytes(4);
        if (mask.length < 4) {
            throw new EOFException();
        }
        byte[] payload = in.readNBytes((int) len);
        if (payload.length < len) {
            throw new EOFException();
        }
        for (int i = 0; i < payload.length; i++) {
            payload[i] ^= mask[i & 3];
        }
        return new Frame(fin, opcode, payload);
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException();
        }
        return b;
    }
}
