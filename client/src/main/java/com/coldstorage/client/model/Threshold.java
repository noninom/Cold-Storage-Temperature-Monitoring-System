package com.coldstorage.client.model;

public record Threshold(double minTemp, double maxTemp, int breachCount, double hysteresis) {
}
