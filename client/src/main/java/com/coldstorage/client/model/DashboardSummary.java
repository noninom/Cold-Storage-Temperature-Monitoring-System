package com.coldstorage.client.model;

import java.time.Instant;

public record DashboardSummary(int sensorsTotal, int sensorsOnline, int sensorsOffline,
                               int activeAlerts, int criticalAlerts, Instant updatedAt) {
}
