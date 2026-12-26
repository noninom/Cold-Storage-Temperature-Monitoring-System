package com.coldstorage.client.config;

import java.net.URI;
import java.util.Objects;

/** Địa chỉ server dạng host:port, ví dụ "192.168.1.10:8080" hoặc "localhost:8080". */
public record ServerAddress(String host, int port) {
    public static final String DEFAULT_TEXT = "localhost:8080";

    public ServerAddress {
        Objects.requireNonNull(host, "host");
        host = host.trim();
        if (host.isBlank()) throw new IllegalArgumentException("Host không được trống");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Port phải từ 1 đến 65535: " + port);
    }

    public static ServerAddress parse(String text) {
        if (text == null || text.isBlank()) return new ServerAddress("localhost", 8080);
        String value = text.trim();
        // Chấp nhận cả "http://host:port" và "host:port"
        value = value.replaceFirst("^https?://", "");
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) {
            throw new IllegalArgumentException("Địa chỉ phải dạng host:port, ví dụ localhost:8080");
        }
        String host = value.substring(0, colon);
        int port;
        try {
            port = Integer.parseInt(value.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Port không hợp lệ: " + value.substring(colon + 1), e);
        }
        // Bỏ qua path nếu người dùng dán thừa
        int slash = host.indexOf('/');
        if (slash >= 0) host = host.substring(0, slash);
        return new ServerAddress(host, port);
    }

    public String baseUrl() {
        return "http://" + host + ":" + port;
    }

    public String apiBaseUrl() {
        return baseUrl() + "/api/v1";
    }

    public URI webSocketUri(String token) {
        return URI.create("ws://" + host + ":" + port + "/ws?token=" + token);
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
