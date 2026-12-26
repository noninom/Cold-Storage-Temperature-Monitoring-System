package com.coldstorage.client.model;

import java.time.Instant;
import java.util.List;

public record ReadingHistory(String sensorId, String interval, Instant from, Instant to,
                             List<ReadingPoint> points) {
    public ReadingHistory {
        points = points == null ? List.of() : List.copyOf(points);
    }
}
