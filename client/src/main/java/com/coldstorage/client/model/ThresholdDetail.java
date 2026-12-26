package com.coldstorage.client.model;

import java.time.Instant;

public record ThresholdDetail(String sensorId, double minTemp, double maxTemp,
                              int breachCount, double hysteresis, Instant updatedAt) {
    public Threshold toThreshold() {
        return new Threshold(minTemp, maxTemp, breachCount, hysteresis);
    }
}
