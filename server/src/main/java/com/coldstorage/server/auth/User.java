package com.coldstorage.server.auth;

public record User(
    long id,
    String username,
    Role role
) {
}
