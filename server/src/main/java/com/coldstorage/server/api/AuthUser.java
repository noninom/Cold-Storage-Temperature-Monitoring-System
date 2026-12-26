package com.coldstorage.server.api;

/** Người dùng đã xác thực (lấy từ JWT). {@code role} là ADMIN hoặc VIEWER. */
public record AuthUser(long id, String username, String role) {

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }
}
