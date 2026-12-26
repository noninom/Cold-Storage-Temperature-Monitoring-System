package com.coldstorage.server.repository;

import java.sql.SQLException;
import java.time.Instant;

public interface SensorRepository
    extends SensorAuthenticator {

    void markOnline(
        String sensorId,
        Instant seenAt
    ) throws SQLException;

    void updateLastSeen(
        String sensorId,
        Instant seenAt
    ) throws SQLException;

    void markOffline(
        String sensorId
    ) throws SQLException;
}
