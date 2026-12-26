package com.coldstorage.client.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Bộ định dạng thuần Java cho giao diện (test được không cần khởi chạy JavaFX). */
final class UiFormat {
    static final DateTimeFormatter TIME = DateTimeFormatter
        .ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneId.systemDefault());
    static final DateTimeFormatter TIME_SHORT = DateTimeFormatter
        .ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    static final DateTimeFormatter TIME_HM = DateTimeFormatter
        .ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private UiFormat() {}

    static String time(Instant instant) {
        return instant == null ? "--" : TIME.format(instant);
    }

    static String timeShort(Instant instant) {
        return instant == null ? "--" : TIME_SHORT.format(instant);
    }

    static String timeHm(Instant instant) {
        return instant == null ? "--" : TIME_HM.format(instant);
    }

    static String temp(Double value) {
        return value == null ? "--" : "%.1f °C".formatted(value);
    }

    static String hum(Double value) {
        return value == null ? "-- %" : "%.1f %%".formatted(value);
    }

    static String oneDecimal(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
