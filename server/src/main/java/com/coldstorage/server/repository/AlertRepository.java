package com.coldstorage.server.repository;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

public interface AlertRepository {

    enum Type {
        HIGH_TEMP,
        LOW_TEMP,
        SENSOR_OFFLINE
    }

    enum Severity {
        WARNING,
        CRITICAL
    }

    record NewAlert(
        String sensorId,
        Type type,
        Severity severity,
        String message,
        BigDecimal value,
        BigDecimal threshold,
        Instant raisedAt
    ) {
    }

    Optional<Map<String, Object>> raise(
        NewAlert alert
    ) throws SQLException;

    Optional<Map<String, Object>> resolveOpen(
        String sensorId,
        Type type,
        Instant resolvedAt
    ) throws SQLException;
}
