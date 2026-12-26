package com.coldstorage.server.alert;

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

    static AlertService noop() {

        return new AlertService() {

            @Override
            public void onSensorOnline(
                String sensorId,
                Instant occurredAt
            ) {
                // Implementation will be provided in T3.
            }

            @Override
            public void onSensorOffline(
                String sensorId,
                Instant occurredAt
            ) {
                // Implementation will be provided in T3.
            }
        };
    }
}
