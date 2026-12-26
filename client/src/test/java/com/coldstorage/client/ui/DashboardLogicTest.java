package com.coldstorage.client.ui;

import static org.junit.jupiter.api.Assertions.*;
import com.coldstorage.client.model.Alert;
import com.coldstorage.client.model.DashboardSummary;
import com.coldstorage.client.model.Reading;
import com.coldstorage.client.model.RealtimeEvents;
import com.coldstorage.client.model.Sensor;
import com.coldstorage.client.model.Threshold;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.junit.jupiter.api.Test;

/** B5: test logic Dashboard thuần Java, KHÔNG khởi chạy JavaFX. */
class DashboardLogicTest {
    private static final Instant T0 = Instant.parse("2026-12-21T08:30:00Z");

    private static Sensor sensor(String id, Sensor.Status status, Reading reading) {
        return new Sensor(id, "Tên " + id, "Kho A", status, true, T0, reading,
            new Threshold(-25.0, -15.0, 2, 0.5), 1);
    }

    @Test
    void formattingHandlesNullLatestReadingAndThresholds() {
        Sensor offline = sensor("S-004", Sensor.Status.OFFLINE, null);
        assertEquals("-- °C", DashboardLogic.formatTemperature(offline));
        assertEquals("-- %", DashboardLogic.formatHumidity(offline));
        assertEquals("Offline", DashboardLogic.formatStatus(offline));
        assertEquals("-25.0 – -15.0 °C", DashboardLogic.formatThresholdRange(offline));
        assertEquals("1", DashboardLogic.formatActiveAlerts(offline));

        Sensor normal = sensor("S-001", Sensor.Status.ONLINE,
            new Reading(-18.4, 62.5, false, T0));
        assertEquals("-18.4 °C", DashboardLogic.formatTemperature(normal));
        assertEquals("62.5 %", DashboardLogic.formatHumidity(normal));
        assertEquals("Online", DashboardLogic.formatStatus(normal));
        assertEquals("dd/MM/yyyy HH:mm:ss".length(), UiFormat.time(T0).length());
        assertEquals("--", UiFormat.time(null));
        String expectedShort = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault()).format(T0);
        String expectedHm = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.systemDefault()).format(T0);
        assertEquals(expectedShort, UiFormat.timeShort(T0));
        assertEquals(expectedHm, UiFormat.timeHm(T0));
        assertEquals("35.2", UiFormat.oneDecimal(35.2));

        Sensor tooHot = sensor("S-003", Sensor.Status.ONLINE,
            new Reading(-12.5, 64.0, true, T0));
        assertEquals("-12.5 °C (Vượt)", DashboardLogic.formatTemperature(tooHot));
        assertEquals("Online • Cửa mở", DashboardLogic.formatStatus(tooHot));
    }

    @Test
    void mapsDashboardSummaryAndRecentAlerts() {
        DashboardLogic logic = DashboardLogic.create();
        DashboardSummary summary = new DashboardSummary(5, 4, 1, 2, 1, T0);
        Reading r = new Reading(-18.4, 62.5, false, T0);
        Alert older = new Alert(11, "S-001", Alert.Type.HIGH_TEMP, Alert.Severity.WARNING,
            Alert.Status.ACTIVE, "cũ", null, -12.5, -15.0, T0.minusSeconds(600), null, null, null);
        Alert newer = new Alert(12, "S-004", Alert.Type.SENSOR_OFFLINE, Alert.Severity.CRITICAL,
            Alert.Status.ACTIVE, "mới", null, null, null, T0, null, null, null);
        logic.applySnapshot(summary,
            List.of(sensor("S-001", Sensor.Status.ONLINE, r),
                sensor("S-004", Sensor.Status.OFFLINE, null)),
            List.of(older, newer));

        assertEquals(5, logic.summary().sensorsTotal());
        assertEquals(4, logic.summary().sensorsOnline());
        assertEquals(1, logic.summary().sensorsOffline());
        assertEquals(2, logic.summary().activeAlerts());
        assertEquals(1, logic.summary().criticalAlerts());
        assertEquals(2, logic.sensors().size());
        assertEquals(12, logic.recentAlerts().get(0).id(), "cảnh báo mới nhất lên đầu");
        assertEquals(11, logic.recentAlerts().get(1).id());
        assertTrue(logic.statusText().contains("WebSocket: Đã kết nối"));
        logic.setFakeRealtime(true);
        assertTrue(logic.statusText().contains("Realtime giả lập"));
    }

    @Test
    void readingNewUpdatesOnlyMatchingSensorWithoutCreatingDuplicate() {
        DashboardLogic logic = DashboardLogic.create();
        Sensor s1 = sensor("S-001", Sensor.Status.ONLINE, new Reading(-18.4, 62.5, false, T0));
        Sensor s4 = sensor("S-004", Sensor.Status.OFFLINE, null);
        logic.applySnapshot(new DashboardSummary(2, 1, 1, 0, 0, T0), List.of(s1, s4), List.of());

        Instant measuredAt = T0.plusSeconds(30);
        RealtimeEvents.ReadingNew ev = new RealtimeEvents.ReadingNew("S-001", -17.9, 60.1, false, measuredAt);
        assertTrue(logic.applyReading(ev, T0.plusSeconds(31)));
        assertEquals(2, logic.sensors().size(), "không được tạo sensor trùng");
        Sensor updated = logic.sensors().stream().filter(s -> s.id().equals("S-001")).findFirst().orElseThrow();
        assertEquals(-17.9, updated.latestReading().temperature());
        assertEquals(T0, updated.lastSeenAt(), "reading.new KHÔNG ghi đè lastSeenAt bằng measuredAt");
        assertNull(logic.sensors().stream().filter(s -> s.id().equals("S-004"))
            .findFirst().orElseThrow().latestReading());

        assertFalse(logic.applyReading(
            new RealtimeEvents.ReadingNew("UNKNOWN", -18, 60, false, T0), T0),
            "sensor lạ không được thêm vào danh sách");
        assertEquals(2, logic.sensors().size());
    }

    @Test
    void sensorStatusUpdatesOnlyMatchingSensor() {
        DashboardLogic logic = DashboardLogic.create();
        Sensor s1 = sensor("S-001", Sensor.Status.ONLINE, new Reading(-18.4, 62.5, false, T0));
        Sensor s4 = sensor("S-004", Sensor.Status.OFFLINE, null);
        logic.applySnapshot(new DashboardSummary(2, 1, 1, 0, 0, T0), List.of(s1, s4), List.of());

        Instant now = T0.plusSeconds(60);
        assertTrue(logic.applyStatus(new RealtimeEvents.SensorStatus("S-004", Sensor.Status.ONLINE, now), now));
        assertEquals(2, logic.sensors().size());
        assertEquals(Sensor.Status.ONLINE, logic.sensors().stream()
            .filter(s -> s.id().equals("S-004")).findFirst().orElseThrow().status());
        assertEquals(Sensor.Status.ONLINE, logic.sensors().stream()
            .filter(s -> s.id().equals("S-001")).findFirst().orElseThrow().status(),
            "sensor khác không bị đổi trạng thái");
        assertEquals(now, logic.sensors().stream()
            .filter(s -> s.id().equals("S-004")).findFirst().orElseThrow().lastSeenAt());
    }
}
