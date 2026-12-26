package com.coldstorage.server.api;

import java.time.Duration;
import java.util.function.Function;

/** Cấu hình REST/WebSocket. Biến môi trường: HTTP_PORT, HTTP_BIND_HOST, JWT_SECRET. */
public record ApiConfig(int port, String bindHost, String jwtSecret, Duration tokenTtl) {

    public static final Duration DEFAULT_TTL = Duration.ofHours(8);

    public ApiConfig {
        if (jwtSecret == null || jwtSecret.length() < 16) {
            throw new IllegalStateException("JWT_SECRET phải có ít nhất 16 ký tự");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalStateException("HTTP_PORT không hợp lệ: " + port);
        }
    }

    public static ApiConfig fromEnv() {
        return from(System::getenv);
    }

    public static ApiConfig from(Function<String, String> env) {
        String port = env.apply("HTTP_PORT");
        String host = env.apply("HTTP_BIND_HOST");
        int p;
        try {
            p = port == null || port.isBlank() ? 8080 : Integer.parseInt(port.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("HTTP_PORT không phải số: " + port);
        }
        return new ApiConfig(p, host == null || host.isBlank() ? "0.0.0.0" : host.trim(),
                env.apply("JWT_SECRET"), DEFAULT_TTL);
    }
}
