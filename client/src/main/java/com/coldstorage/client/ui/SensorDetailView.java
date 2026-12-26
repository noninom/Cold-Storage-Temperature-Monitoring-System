package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.ReadingHistory;
import com.coldstorage.client.model.Sensor;
import java.time.Instant;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

public final class SensorDetailView {
    private final DashboardApi api;
    private final ComboBox<String> sensorBox = new ComboBox<>();
    private final LineChart<Number, Number> chart;
    private final Label info = new Label("Đang tải...");
    private final VBox root;

    @SuppressWarnings("unchecked")
    public SensorDetailView(DashboardApi api) {
        this.api = api;
        NumberAxis x = new NumberAxis();
        x.setLabel("Thời gian (epoch sec)");
        NumberAxis y = new NumberAxis();
        y.setLabel("Nhiệt độ °C");
        chart = new LineChart<>(x, y);
        chart.setTitle("Nhiệt độ realtime / lịch sử");
        Button load = new Button("Tải biểu đồ");
        load.setOnAction(e -> load());
        sensorBox.setOnAction(e -> load());
        HBox bar = new HBox(10, new Label("Sensor"), sensorBox, load);
        root = new VBox(12, new Label("Chi tiết cảm biến"), bar, info, chart);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("screen");
    }

    public VBox getRoot() {
        return root;
    }

    public void load() {
        if (sensorBox.getItems().isEmpty()) {
            api.sensors().whenComplete((sensors, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    info.setText("Lỗi tải danh sách sensor: " + messageOf(ex));
                    return;
                }
                sensorBox.setItems(FXCollections.observableArrayList(
                    sensors.stream().map(Sensor::id).toList()));
                if (!sensors.isEmpty()) {
                    sensorBox.setValue(sensors.get(0).id());
                }
            }));
            return;
        }
        String id = sensorBox.getValue();
        if (id == null) {
            return;
        }
        Instant to = Instant.now();
        Instant from = to.minusSeconds(3600);
        api.sensor(id).thenCombine(api.readings(id, from, to, "raw"), (sensor, history) -> {
            Platform.runLater(() -> render(sensor, history));
            return null;
        }).exceptionally(ex -> {
            Platform.runLater(() -> info.setText("Lỗi: " + messageOf(ex)));
            return null;
        });
    }

    private void render(Sensor s, ReadingHistory hist) {
        info.setText("%s — %s | %s | %.1f–%.1f°C".formatted(
            s.id(), s.name(), s.location(), s.threshold().minTemp(), s.threshold().maxTemp()));
        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        series.setName(s.id());
        hist.points().forEach(p -> series.getData().add(
            new XYChart.Data<>(p.ts().getEpochSecond(), p.temperature())));
        chart.getData().setAll(series);
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
