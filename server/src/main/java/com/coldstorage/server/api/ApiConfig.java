package com.coldstorage.server.api;

import java.util.function.Function;

/** Cấu hình REST/WebSocket. Biến môi trường: HTTP_PORT (mặc định 8080), HTTP_BIND_HOST (mặc định 0.0.0.0). */
public record ApiConfig(int port, String bindHost) {

    public ApiConfig {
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
        return new ApiConfig(p, host == null || host.isBlank() ? "0.0.0.0" : host.trim());
    }
}
