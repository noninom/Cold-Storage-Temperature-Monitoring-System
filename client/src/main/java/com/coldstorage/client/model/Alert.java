package com.coldstorage.client.model;

import java.time.Instant;

public record Alert(long id, String sensorId, Type type, Severity severity, Status status,
                    String message, String reason, Double value, Double threshold,
                    Instant raisedAt, Instant acknowledgedAt, String acknowledgedBy, Instant resolvedAt) {
    public enum Type { HIGH_TEMP, LOW_TEMP, SENSOR_OFFLINE, DATA_ANOMALY }
    public enum Severity { WARNING, CRITICAL }
    public enum Status { ACTIVE, ACKNOWLEDGED, RESOLVED }

    public Alert acknowledged(Instant at, String by) {
        Status next = type == Type.DATA_ANOMALY ? Status.RESOLVED : Status.ACKNOWLEDGED;
        return new Alert(id, sensorId, type, severity, next, message, reason, value, threshold,
                raisedAt, at, by, type == Type.DATA_ANOMALY ? at : resolvedAt);
    }
}
