package com.coldstorage.client.model;

import java.time.Instant;

public record Sensor(String id, String name, String location, Status status, boolean enabled,
                     Instant lastSeenAt, Reading latestReading, Threshold threshold, int activeAlertCount) {
    public enum Status { ONLINE, OFFLINE }

    /** Cập nhật số đo mới; lastSeenAt là thời điểm nhận gói tin, không ghi đè bằng measuredAt. */
    public Sensor withLatestReading(Reading reading) {
        return new Sensor(id, name, location, status, enabled, lastSeenAt,
                reading, threshold, activeAlertCount);
    }

    public Sensor withStatus(Status newStatus, Instant seenAt) {
        return new Sensor(id, name, location, newStatus, enabled, seenAt,
                latestReading, threshold, activeAlertCount);
    }

    public Sensor withThreshold(Threshold newThreshold) {
        return new Sensor(id, name, location, status, enabled, lastSeenAt,
                latestReading, newThreshold, activeAlertCount);
    }

    public Sensor withActiveAlertCount(int count) {
        return new Sensor(id, name, location, status, enabled, lastSeenAt,
                latestReading, threshold, count);
    }
}
