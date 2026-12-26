package com.coldstorage.client.ui;

import com.coldstorage.client.model.Alert;
import com.coldstorage.client.model.DashboardSummary;
import com.coldstorage.client.model.Reading;
import com.coldstorage.client.model.RealtimeEvents;
import com.coldstorage.client.model.Sensor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** B5: Logic Dashboard thuần Java, tách khỏi View để unit test không khởi chạy JavaFX. */
final class DashboardLogic {
    private final List<Sensor> sensors = new ArrayList<>();
    private DashboardSummary summary;
    private List<Alert> recentAlerts = List.of();
    private String statusText = "";
    private boolean fakeRealtime;

    private DashboardLogic() {}

    static DashboardLogic create() {
        return new DashboardLogic();
    }

    /** Mapping DashboardSummary + danh sách sensor + cảnh báo thành trạng thái hiển thị. */
    void applySnapshot(DashboardSummary s, List<Sensor> sensorList, List<Alert> openAlerts) {
        if (s == null) {
            return;
        }
        this.summary = s;
        this.sensors.clear();
        if (sensorList != null) {
            sensorList.forEach(this.sensors::add);
        }
        this.recentAlerts = openAlerts == null ? List.of() : openAlerts.stream()
            .sorted(Comparator.comparing(Alert::raisedAt,
                Comparator.nullsLast(Comparator.naturalOrder())).reversed())
            .toList();
        updateStatus(s.updatedAt());
    }

    /** Cập nhật một sensor theo reading.new (không tạo sensor trùng); KHÔNG ghi đè lastSeenAt. */
    boolean applyReading(RealtimeEvents.ReadingNew ev, Instant now) {
        if (ev == null || ev.sensorId() == null) {
            return false;
        }
        Sensor existing = find(ev.sensorId());
        if (existing == null) {
            return false;
        }
        Reading reading = ev.toReading();
        replace(existing.withLatestReading(reading));
        updateStatus(now);
        return true;
    }

    /** Cập nhật trạng thái một sensor theo sensor.status (không tạo sensor trùng). */
    boolean applyStatus(RealtimeEvents.SensorStatus ev, Instant now) {
        if (ev == null || ev.sensorId() == null) {
            return false;
        }
        Sensor existing = find(ev.sensorId());
        if (existing == null) {
            return false;
        }
        replace(existing.withStatus(ev.status(), now));
        updateStatus(now);
        return true;
    }

    void setFakeRealtime(boolean fake) {
        this.fakeRealtime = fake;
        if (summary != null) {
            updateStatus(summary.updatedAt());
        }
    }

    /** Định dạng nhiệt độ: "-- °C" khi latestReading = null, thêm nhãn vượt ngưỡng nếu có. */
    static String formatTemperature(Sensor s) {
        if (s == null || s.latestReading() == null) {
            return "-- °C";
        }
        double t = s.latestReading().temperature();
        String suffix = "";
        if (s.threshold() != null) {
            if (t > s.threshold().maxTemp()) {
                suffix = " (Vượt)";
            } else if (t < s.threshold().minTemp()) {
                suffix = " (Thấp)";
            }
        }
        return UiFormat.temp(t) + suffix;
    }

    static String formatHumidity(Sensor s) {
        if (s == null || s.latestReading() == null) {
            return "-- %";
        }
        return UiFormat.hum(s.latestReading().humidity());
    }

    static String formatStatus(Sensor s) {
        if (s == null) {
            return "--";
        }
        String base = s.status() == Sensor.Status.ONLINE ? "Online" : "Offline";
        return s.latestReading() != null && s.latestReading().doorOpen()
            ? base + " • Cửa mở" : base;
    }

    static String formatThresholdRange(Sensor s) {
        if (s == null || s.threshold() == null) {
            return "--";
        }
        return UiFormat.oneDecimal(s.threshold().minTemp()) + " – "
            + UiFormat.oneDecimal(s.threshold().maxTemp()) + " °C";
    }

    static String formatActiveAlerts(Sensor s) {
        return s == null ? "--" : String.valueOf(s.activeAlertCount());
    }

    List<Sensor> sensors() {
        return List.copyOf(sensors);
    }

    DashboardSummary summary() {
        return summary;
    }

    List<Alert> recentAlerts() {
        return recentAlerts;
    }

    String statusText() {
        return statusText;
    }

    private Sensor find(String id) {
        return sensors.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
    }

    private void replace(Sensor updated) {
        for (int i = 0; i < sensors.size(); i++) {
            if (sensors.get(i).id().equals(updated.id())) {
                sensors.set(i, updated);
                return;
            }
        }
    }

    private void updateStatus(Instant at) {
        String mode = fakeRealtime ? "Realtime giả lập" : "WebSocket: Đã kết nối";
        statusText = mode + " | Cập nhật: " + UiFormat.time(at);
    }

    static String errorMessage(String prefix, Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        String msg = cause.getMessage();
        return (msg == null || msg.isBlank())
            ? prefix + ": lỗi không xác định."
            : prefix + ": " + msg.replaceAll("\\s+", " ").trim();
    }
}
