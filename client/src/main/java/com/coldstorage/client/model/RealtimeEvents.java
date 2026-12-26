package com.coldstorage.client.model;

import java.time.Instant;

/**
 * Payload của các sự kiện WebSocket trong docs/API.md mục 4.
 * Tương ứng lần lượt: reading.new, sensor.status, alert.raised, alert.updated.
 */
public final class RealtimeEvents {
    private RealtimeEvents() {
    }

    public record ReadingNew(String sensorId, double temperature, double humidity,
                             boolean doorOpen, Instant measuredAt) {
        public Reading toReading() {
            return new Reading(temperature, humidity, doorOpen, measuredAt);
        }
    }

    public record SensorStatus(String sensorId, Sensor.Status status, Instant lastSeenAt) {
    }
}
