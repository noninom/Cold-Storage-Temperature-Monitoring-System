package com.coldstorage.client.model;

import java.time.Instant;

public record ReadingPoint(Instant ts, double temperature, double minTemp, double maxTemp,
                           double humidity, int count) {
    public static ReadingPoint raw(Reading reading) {
        return new ReadingPoint(reading.measuredAt(), reading.temperature(), reading.temperature(),
                reading.temperature(), reading.humidity(), 1);
    }
}
