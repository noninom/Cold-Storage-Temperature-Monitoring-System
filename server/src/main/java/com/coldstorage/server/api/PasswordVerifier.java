package com.coldstorage.server.api;

/**
 * So khớp mật khẩu với hash lưu trong bảng users (BCrypt).
 * Tách thành interface để test không cần thư viện BCrypt. Bản thật: {@link BcryptPasswordVerifier}.
 */
@FunctionalInterface
public interface PasswordVerifier {
    boolean matches(String plainPassword, String passwordHash);
}
