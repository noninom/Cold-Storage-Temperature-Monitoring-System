package com.coldstorage.client.model;

public record User(long id, String username, Role role) {
    public enum Role { ADMIN, VIEWER }
}
