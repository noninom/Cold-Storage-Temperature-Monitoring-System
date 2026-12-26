package com.coldstorage.client.model;

import java.time.Instant;

public record Reading(double temperature, double humidity, boolean doorOpen, Instant measuredAt) {
}
