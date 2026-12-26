package com.coldstorage.server.repository;

import java.sql.SQLException;
import java.time.Instant;

public interface SensorRepository extends SensorAuthenticator {

    record StatusUpdate(boolean changed, Instant lastSeenAt) {
    }

    StatusUpdate markOnline(String sensorId, Instant seenAt)
        throws SQLException;

    void updateLastSeen(String sensorId, Instant seenAt)
        throws SQLException;

    StatusUpdate markOffline(String sensorId)
        throws SQLException;
}
