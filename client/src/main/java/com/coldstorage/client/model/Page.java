package com.coldstorage.client.model;

import java.util.List;

public record Page<T>(List<T> items, int page, int size, long total) {
    public Page {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
