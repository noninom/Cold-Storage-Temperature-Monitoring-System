package com.coldstorage.server.auth;

import java.time.Instant;

public record LoginResult(
    String token,
    Instant expiresAt,
    User user
) {
    @Override
    public String toString() {
        return "LoginResult[token=REDACTED, expiresAt="
            + expiresAt + ", user=" + user + "]";
    }
}
