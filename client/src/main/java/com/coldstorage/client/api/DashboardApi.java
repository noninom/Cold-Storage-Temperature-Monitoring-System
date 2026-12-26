package com.coldstorage.client.api;

import com.coldstorage.client.model.*;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Hợp đồng dữ liệu bất đồng bộ của client, khớp 100% docs/API.md.
 * Mọi phương thức trả CompletableFuture: FakeDashboardApi hoàn tất ngay,
 * HttpDashboardApi dùng HttpClient.sendAsync. View luôn xử lý kết quả bằng
 * thenAccept + Platform.runLater, không bao giờ join()/get() trên FX thread.
 */
public interface DashboardApi extends AutoCloseable {
    CompletableFuture<LoginResponse> login(String username, String password);

    CompletableFuture<User> me();

    CompletableFuture<List<Sensor>> sensors();

    CompletableFuture<Sensor> sensor(String sensorId);

    CompletableFuture<ReadingHistory> readings(String sensorId, Instant from, Instant to, String interval);

    CompletableFuture<ThresholdDetail> threshold(String sensorId);

    CompletableFuture<ThresholdDetail> updateThreshold(String sensorId, UpdateThresholdRequest request);

    CompletableFuture<Page<Alert>> alerts(String status, String type, String sensorId,
                                         Instant from, Instant to, int page, int size);

    CompletableFuture<Alert> acknowledge(long alertId);

    CompletableFuture<DashboardSummary> summary();

    /** Đăng ký nghe sự kiện realtime: reading.new, sensor.status, alert.raised, alert.updated. */
    void setOnReadingNew(Consumer<RealtimeEvents.ReadingNew> handler);

    void setOnSensorStatus(Consumer<RealtimeEvents.SensorStatus> handler);

    void setOnAlertRaised(Consumer<Alert> handler);

    void setOnAlertUpdated(Consumer<Alert> handler);

    void startRealtime();

    void stopRealtime();

    @Override
    default void close() {
        stopRealtime();
    }
}
