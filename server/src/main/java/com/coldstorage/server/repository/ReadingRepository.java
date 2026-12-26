package com.coldstorage.server.repository;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;

public interface ReadingRepository {

    boolean save(
        String sensorId,
        BigDecimal temperature,
        BigDecimal humidity,
        boolean doorOpen,
        Instant measuredAt,
        Instant receivedAt
    ) throws SQLException;
}
