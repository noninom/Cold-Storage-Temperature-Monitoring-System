package com.coldstorage.server.repository;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Optional;

public interface ThresholdRepository {

    Optional<Threshold> findBySensorId(
        String sensorId
    ) throws SQLException;

    record Threshold(
        String sensorId,
        BigDecimal minTemp,
        BigDecimal maxTemp,
        int breachCount,
        BigDecimal hysteresis
    ) {
    }
}
