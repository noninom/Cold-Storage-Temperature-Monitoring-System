package com.coldstorage.server.auth;

import at.favre.lib.crypto.bcrypt.BCrypt;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class PasswordHasher {

    private static final int COST = 12;
    private static final int MAX_PASSWORD_BYTES = 72;

    public String hash(String password) {

        if (!isValidPassword(password)) {
            throw new IllegalArgumentException(
                "Invalid password"
            );
        }

        char[] characters = password.toCharArray();

        try {
            return BCrypt.withDefaults()
                .hashToString(COST, characters);
        } finally {
            Arrays.fill(characters, '\0');
        }
    }

    public boolean matches(
        String password,
        String passwordHash
    ) {

        if (!isValidPassword(password)
            || passwordHash == null
            || passwordHash.isBlank()) {

            return false;
        }

        char[] characters = password.toCharArray();

        try {
            return BCrypt.verifyer()
                .verify(characters, passwordHash)
                .verified;

        } catch (IllegalArgumentException e) {

            return false;

        } finally {
            Arrays.fill(characters, '\0');
        }
    }

    private boolean isValidPassword(String password) {

        return password != null
            && !password.isBlank()
            && password.indexOf(0) < 0
            && password.getBytes(
            StandardCharsets.UTF_8
        ).length <= MAX_PASSWORD_BYTES;
    }
}
