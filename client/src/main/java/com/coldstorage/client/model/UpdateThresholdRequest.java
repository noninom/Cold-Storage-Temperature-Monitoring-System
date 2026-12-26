package com.coldstorage.client.model;

public record UpdateThresholdRequest(double minTemp, double maxTemp, int breachCount, double hysteresis) {
    public void validate() {
        if (!(minTemp < maxTemp)) {
            throw new IllegalArgumentException("minTemp phải nhỏ hơn maxTemp");
        }
        if (breachCount < 1 || breachCount > 10) {
            throw new IllegalArgumentException("breachCount phải từ 1 đến 10");
        }
        if (hysteresis < 0) {
            throw new IllegalArgumentException("hysteresis phải >= 0");
        }
    }
}
