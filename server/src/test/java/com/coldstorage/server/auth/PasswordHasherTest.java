package com.coldstorage.server.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordHasherTest {

    private final PasswordHasher passwordHasher =
        new PasswordHasher();

    @Test
    void hashesPasswordAndVerifiesCorrectPassword() {

        String password = "unit-test-password";

        String hash = passwordHasher.hash(password);

        assertNotEquals(password, hash);

        assertTrue(
            passwordHasher.matches(password, hash)
        );
    }

    @Test
    void rejectsIncorrectPassword() {

        String hash = passwordHasher.hash(
            "unit-test-password"
        );

        assertFalse(
            passwordHasher.matches(
                "incorrect-password",
                hash
            )
        );
    }

    @Test
    void generatesDifferentHashesForSamePassword() {

        String password = "unit-test-password";

        String firstHash = passwordHasher.hash(password);

        String secondHash = passwordHasher.hash(password);

        assertNotEquals(firstHash, secondHash);

        assertTrue(
            passwordHasher.matches(password, firstHash)
        );

        assertTrue(
            passwordHasher.matches(password, secondHash)
        );
    }

    @Test
    void rejectsInvalidPasswords() {

        assertThrows(
            IllegalArgumentException.class,
            () -> passwordHasher.hash(null)
        );

        assertThrows(
            IllegalArgumentException.class,
            () -> passwordHasher.hash("")
        );

        assertThrows(
            IllegalArgumentException.class,
            () -> passwordHasher.hash(" ")
        );

        assertThrows(
            IllegalArgumentException.class,
            () -> passwordHasher.hash("a".repeat(73))
        );
    }

    @Test
    void rejectsInvalidPasswordHashes() {

        assertFalse(
            passwordHasher.matches(
                "unit-test-password",
                null
            )
        );

        assertFalse(
            passwordHasher.matches(
                "unit-test-password",
                ""
            )
        );

        assertFalse(
            passwordHasher.matches(
                "unit-test-password",
                "invalid-hash"
            )
        );
    }
}
