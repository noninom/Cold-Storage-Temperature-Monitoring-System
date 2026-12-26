package com.coldstorage.client.model;

import java.time.Instant;

public record LoginResponse(String token, Instant expiresAt, User user) {
}
