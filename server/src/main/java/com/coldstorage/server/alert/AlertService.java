package com.coldstorage.server.alert;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;

public interface AlertService {

    void onSensorOnline(
        String sensorId,
        Instant occurredAt
    ) throws SQLException;

    void onSensorOffline(
        String sensorId,
        Instant occurredAt
    ) throws SQLException;

    default void onReading(
        String sensorId,
        BigDecimal temperature,
        Instant measuredAt,
        Instant receivedAt
    ) throws SQLException {
        // Optional reading evaluation.
    }

    default void resetSensor(String sensorId) {
        // Optional state reset.
    }

    static AlertService noop() {

        return new AlertService() {

            @Override
            public void onSensorOnline(
                String sensorId,
                Instant occurredAt
            ) {
                // No alert processing.
            }

            @Override
            public void onSensorOffline(
                String sensorId,
                Instant occurredAt
            ) {
                // No alert processing.
            }
        };
    }
}
