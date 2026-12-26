package com.coldstorage.client.api;

import com.coldstorage.client.model.Alert;
import com.coldstorage.client.model.DashboardSummary;
import com.coldstorage.client.model.LoginResponse;
import com.coldstorage.client.model.Page;
import com.coldstorage.client.model.Reading;
import com.coldstorage.client.model.ReadingHistory;
import com.coldstorage.client.model.ReadingPoint;
import com.coldstorage.client.model.RealtimeEvents;
import com.coldstorage.client.model.Sensor;
import com.coldstorage.client.model.Threshold;
import com.coldstorage.client.model.ThresholdDetail;
import com.coldstorage.client.model.UpdateThresholdRequest;
import com.coldstorage.client.model.User;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Dữ liệu giả đọc từ /fake/*.json (chính là JSON mẫu trong docs/API.md), tự phát sự kiện realtime. */
public final class FakeDashboardApi implements DashboardApi {
    private final FakeDataResources resources = new FakeDataResources();
    private final List<Sensor> sensors;
    private final List<Alert> alerts;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private final Random random = new Random(42);
    private volatile boolean running;
    private long nextAlertId;
    private Consumer<RealtimeEvents.ReadingNew> onReading = e -> {};
    private Consumer<RealtimeEvents.SensorStatus> onStatus = e -> {};
    private Consumer<Alert> onRaised = e -> {};
    private Consumer<Alert> onUpdated = e -> {};

    public FakeDashboardApi() {
        this.sensors = new ArrayList<>(resources.sensors());
        this.alerts = new ArrayList<>(resources.alerts());
        this.nextAlertId = alerts.stream().mapToLong(Alert::id).max().orElse(10) + 1;
    }

    @Override
    public CompletableFuture<LoginResponse> login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return failed(new IllegalArgumentException("Vui lòng nhập tài khoản và mật khẩu"));
        }
        LoginResponse sample = resources.login();
        User user = "admin".equalsIgnoreCase(username.trim())
            ? sample.user()
            : new User(2, username.trim(), User.Role.VIEWER);
        LoginResponse response = new LoginResponse(
            sample.token(), Instant.now().plusSeconds(8 * 3600), user);
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<User> me() {
        return CompletableFuture.completedFuture(resources.login().user());
    }

    @Override
    public synchronized CompletableFuture<List<Sensor>> sensors() {
        return CompletableFuture.completedFuture(List.copyOf(sensors));
    }

    @Override
    public synchronized CompletableFuture<Sensor> sensor(String sensorId) {
        return sensors.stream()
            .filter(s -> s.id().equals(sensorId))
            .findFirst()
            .map(CompletableFuture::completedFuture)
            .orElseGet(() -> failed(new NoSuchElementException("Không tìm thấy sensor " + sensorId)));
    }

    @Override
    public CompletableFuture<ReadingHistory> readings(String sensorId, Instant from, Instant to, String interval) {
        Sensor s = sensors.stream()
            .filter(item -> item.id().equals(sensorId))
            .findFirst()
            .orElse(null);
        if (s == null) {
            return failed(new NoSuchElementException("Không tìm thấy sensor " + sensorId));
        }
        String iv = interval == null ? "raw" : interval;
        long step = switch (iv) {
            case "1m" -> 60;
            case "5m" -> 300;
            case "1h" -> 3600;
            default -> 10;
        };
        List<ReadingPoint> points = resources.readings().points();
        List<ReadingPoint> result = new ArrayList<>();
        double base = s.latestReading() != null ? s.latestReading().temperature() : -18.0;
        Instant start = from == null ? Instant.now().minusSeconds(3600) : from;
        Instant end = to == null ? Instant.now() : to;
        Random r = new Random(sensorId.hashCode());
        Instant t = start;
        while (!t.isAfter(end) && result.size() < 2000) {
            double v = Math.round((base + (r.nextDouble() - 0.5)) * 10) / 10.0;
            double h = Math.round((60 + r.nextDouble() * 10) * 10) / 10.0;
            result.add("raw".equals(iv)
                ? new ReadingPoint(t, v, v, v, h, 1)
                : new ReadingPoint(t, v, v - 0.7, v + 0.7, h, (int) step));
            t = t.plusSeconds(step);
        }
        if (result.isEmpty() && !points.isEmpty()) {
            result.add(points.get(0));
        }
        return CompletableFuture.completedFuture(
            new ReadingHistory(sensorId, iv, start, end, result));
    }

    @Override
    public synchronized CompletableFuture<ThresholdDetail> threshold(String sensorId) {
        Sensor s = sensors.stream()
            .filter(item -> item.id().equals(sensorId))
            .findFirst()
            .orElse(null);
        if (s == null) {
            return failed(new NoSuchElementException("Không tìm thấy sensor " + sensorId));
        }
        Threshold sample = resources.threshold().toThreshold();
        Threshold current = s.threshold() == null ? sample : s.threshold();
        ThresholdDetail detail = new ThresholdDetail(
            s.id(), current.minTemp(), current.maxTemp(), current.breachCount(),
            current.hysteresis(), Instant.now());
        return CompletableFuture.completedFuture(detail);
    }

    @Override
    public synchronized CompletableFuture<ThresholdDetail> updateThreshold(
        String sensorId, UpdateThresholdRequest request) {
        try {
            request.validate();
        } catch (Exception ex) {
            return failed(ex);
        }
        for (int i = 0; i < sensors.size(); i++) {
            if (sensors.get(i).id().equals(sensorId)) {
                Threshold th = new Threshold(request.minTemp(), request.maxTemp(),
                    request.breachCount(), request.hysteresis());
                sensors.set(i, sensors.get(i).withThreshold(th));
                return CompletableFuture.completedFuture(new ThresholdDetail(
                    sensorId, th.minTemp(), th.maxTemp(), th.breachCount(),
                    th.hysteresis(), Instant.now()));
            }
        }
        return failed(new NoSuchElementException("Không tìm thấy sensor " + sensorId));
    }

    @Override
    public synchronized CompletableFuture<Page<Alert>> alerts(String status, String type, String sensorId,
                                                              Instant from, Instant to, int page, int size) {
        Set<String> statuses = (status == null || status.isBlank())
            ? Set.of()
            : java.util.Arrays.stream(status.split(","))
                .map(String::trim)
                .map(s -> s.toUpperCase(Locale.ROOT))
                .collect(Collectors.toSet());
        List<Alert> filtered = alerts.stream()
            .filter(a -> statuses.isEmpty() || statuses.contains(a.status().name()))
            .filter(a -> type == null || type.isBlank() || a.type().name().equals(type))
            .filter(a -> sensorId == null || sensorId.isBlank() || a.sensorId().equals(sensorId))
            .toList();
        return CompletableFuture.completedFuture(
            new Page<>(filtered, page <= 0 ? 1 : page, size <= 0 ? 50 : size, filtered.size()));
    }

    @Override
    public synchronized CompletableFuture<Alert> acknowledge(long alertId) {
        for (int i = 0; i < alerts.size(); i++) {
            Alert a = alerts.get(i);
            if (a.id() == alertId) {
                if (a.status() == Alert.Status.RESOLVED) {
                    return failed(new IllegalStateException("Cảnh báo đã RESOLVED"));
                }
                Alert updated = a.acknowledged(Instant.now(), resources.login().user().username());
                alerts.set(i, updated);
                scheduler.execute(() -> onUpdated.accept(updated));
                return CompletableFuture.completedFuture(updated);
            }
        }
        return failed(new NoSuchElementException("Không tìm thấy alert " + alertId));
    }

    @Override
    public synchronized CompletableFuture<DashboardSummary> summary() {
        DashboardSummary sample = resources.summary();
        long online = sensors.stream().filter(s -> s.status() == Sensor.Status.ONLINE).count();
        long active = alerts.stream().filter(a -> a.status() != Alert.Status.RESOLVED).count();
        long critical = alerts.stream()
            .filter(a -> a.status() != Alert.Status.RESOLVED && a.severity() == Alert.Severity.CRITICAL)
            .count();
        return CompletableFuture.completedFuture(new DashboardSummary(
            sensors.size(), (int) online, (int) (sensors.size() - online),
            (int) active, (int) critical, Instant.now()));
    }

    @Override
    public void setOnReadingNew(Consumer<RealtimeEvents.ReadingNew> handler) {
        onReading = handler == null ? e -> {} : handler;
    }

    @Override
    public void setOnSensorStatus(Consumer<RealtimeEvents.SensorStatus> handler) {
        onStatus = handler == null ? e -> {} : handler;
    }

    @Override
    public void setOnAlertRaised(Consumer<Alert> handler) {
        onRaised = handler == null ? e -> {} : handler;
    }

    @Override
    public void setOnAlertUpdated(Consumer<Alert> handler) {
        onUpdated = handler == null ? e -> {} : handler;
    }

    @Override
    public void startRealtime() {
        if (running) {
            return;
        }
        running = true;
        scheduler.scheduleAtFixedRate(this::tickReading, 2, 2, TimeUnit.SECONDS);
        scheduler.scheduleAtFixedRate(this::tickStatus, 15, 30, TimeUnit.SECONDS);
    }

    @Override
    public void stopRealtime() {
        running = false;
    }

    @Override
    public synchronized void close() {
        stopRealtime();
        scheduler.shutdownNow();
    }

    /** Sinh một số đo mới và phát reading.new (có thể gọi trực tiếp trong test). */
    public synchronized void tickReading() {
        if (!running) {
            return;
        }
        List<Sensor> online = sensors.stream()
            .filter(s -> s.status() == Sensor.Status.ONLINE && s.latestReading() != null)
            .toList();
        if (online.isEmpty()) {
            return;
        }
        Sensor s = online.get(random.nextInt(online.size()));
        double base = s.latestReading().temperature();
        double v = Math.round((base + (random.nextDouble() - 0.5) * 0.6) * 10) / 10.0;
        double h = Math.round((55 + random.nextDouble() * 20) * 10) / 10.0;
        Reading reading = new Reading(v, h, random.nextDouble() < 0.05, Instant.now());
        for (int i = 0; i < sensors.size(); i++) {
            if (sensors.get(i).id().equals(s.id())) {
                sensors.set(i, sensors.get(i).withLatestReading(reading));
            }
        }
        RealtimeEvents.ReadingNew event = new RealtimeEvents.ReadingNew(
            s.id(), reading.temperature(), reading.humidity(), reading.doorOpen(), reading.measuredAt());
        scheduler.execute(() -> onReading.accept(event));
    }

    private synchronized void tickStatus() {
        if (!running) {
            return;
        }
        Sensor s = sensors.get(random.nextInt(sensors.size()));
        Sensor.Status next = s.status() == Sensor.Status.ONLINE
            ? Sensor.Status.OFFLINE
            : Sensor.Status.ONLINE;
        for (int i = 0; i < sensors.size(); i++) {
            if (sensors.get(i).id().equals(s.id())) {
                sensors.set(i, sensors.get(i).withStatus(next, Instant.now()));
            }
        }
        scheduler.execute(() -> onStatus.accept(
            new RealtimeEvents.SensorStatus(s.id(), next, Instant.now())));
    }

    private static <T> CompletableFuture<T> failed(Throwable ex) {
        return CompletableFuture.failedFuture(ex);
    }
}
