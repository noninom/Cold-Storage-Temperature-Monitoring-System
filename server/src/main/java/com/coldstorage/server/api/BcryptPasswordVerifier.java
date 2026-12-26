package com.coldstorage.server.api;

import at.favre.lib.crypto.bcrypt.BCrypt;

/** Dùng thư viện at.favre.lib:bcrypt (đã có trong server/pom.xml). */
public final class BcryptPasswordVerifier implements PasswordVerifier {

    @Override
    public boolean matches(String plainPassword, String passwordHash) {
        if (plainPassword == null || passwordHash == null) {
            return false;
        }
        try {
            return BCrypt.verifyer().verify(plainPassword.toCharArray(), passwordHash).verified;
        } catch (IllegalArgumentException e) {
            return false; // hash hỏng/không đúng định dạng
        }
    }
}
