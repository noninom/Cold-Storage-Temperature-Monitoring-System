package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.Sensor;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/** Màn 04 - Lịch sử số đo (Stitch 04): lọc sensor/thời gian/interval, bảng số làm tròn 1 chữ số thập phân. */
public final class HistoryView {
    private final DashboardApi api;
    private final ComboBox<String> sensorBox = new ComboBox<>();
    private final ComboBox<String> intervalBox = new ComboBox<>(FXCollections.observableArrayList("raw", "1m", "5m", "1h"));
    private final DatePicker fromPicker = new DatePicker(LocalDate.now().minusDays(1));
    private final DatePicker toPicker = new DatePicker(LocalDate.now());
    private final TableView<com.coldstorage.client.model.ReadingPoint> table = new TableView<>();
    private final Label status = new Label();
    private final VBox root;

    public HistoryView(DashboardApi api) {
        this.api = api;
        intervalBox.setValue("5m");
        Label title = new Label("Lịch sử số đo");
        title.getStyleClass().add("h1");

        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getColumns().add(col("Thời gian", p -> UiFormat.time(p.ts())));
        table.getColumns().add(col("Nhiệt độ TB (°C)", p -> UiFormat.oneDecimal(p.temperature())));
        table.getColumns().add(col("Min (°C)", p -> UiFormat.oneDecimal(p.minTemp())));
        table.getColumns().add(col("Max (°C)", p -> UiFormat.oneDecimal(p.maxTemp())));
        table.getColumns().add(col("Độ ẩm (%)", p -> UiFormat.oneDecimal(p.humidity())));
        table.getColumns().add(col("Số mẫu", p -> String.valueOf(p.count())));
        table.setPlaceholder(new Label("Chưa có dữ liệu. Hãy chọn bộ lọc rồi nhấn Áp dụng."));
        table.setPrefHeight(420);

        Button load = new Button("Áp dụng");
        load.getStyleClass().add("primary");
        load.setOnAction(e -> load());
        Button clear = new Button("Xóa bộ lọc");
        clear.setOnAction(e -> {
            intervalBox.setValue("5m");
            fromPicker.setValue(LocalDate.now().minusDays(1));
            toPicker.setValue(LocalDate.now());
            load();
        });

        HBox bar = new HBox(10, new Label("Cảm biến"), sensorBox, new Label("Từ"), fromPicker,
            new Label("Đến"), toPicker, new Label("Interval"), intervalBox, load, clear);
        bar.setSpacing(8);

        VBox card = new VBox(12, bar, status, table);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(16));
        VBox.setVgrow(table, Priority.ALWAYS);

        Label source = new Label("Nguồn: REST GET /sensors/{id}/readings (tối đa 2000 điểm/lần gọi). Khoảng dài hãy dùng 1m/5m/1h.");
        source.getStyleClass().add("muted");

        root = new VBox(14, title, card, source);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("screen");
    }

    @SuppressWarnings("unchecked")
    private TableColumn<com.coldstorage.client.model.ReadingPoint, String> col(
        String title, java.util.function.Function<com.coldstorage.client.model.ReadingPoint, String> fn) {
        TableColumn<com.coldstorage.client.model.ReadingPoint, String> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new SimpleStringProperty(fn.apply(d.getValue())));
        return c;
    }

    public VBox getRoot() {
        return root;
    }

    public void load() {
        if (sensorBox.getItems().isEmpty()) {
            api.sensors().whenComplete((sensors, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    status.setText("Lỗi tải sensor: " + messageOf(ex));
                    return;
                }
                sensorBox.getItems().setAll(sensors.stream().map(Sensor::id).toList());
                if (!sensors.isEmpty()) {
                    sensorBox.setValue(sensors.get(0).id());
                    fetchReadings();
                }
            }));
            return;
        }
        fetchReadings();
    }

    private void fetchReadings() {
        String id = sensorBox.getValue();
        if (id == null) {
            return;
        }
        Instant from = (fromPicker.getValue() == null ? LocalDate.now().minusDays(1) : fromPicker.getValue())
            .atStartOfDay(ZoneId.systemDefault()).toInstant();
        Instant to = (toPicker.getValue() == null ? LocalDate.now() : toPicker.getValue())
            .plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant();
        if (!to.isAfter(from)) {
            to = from.plusSeconds(86400);
        }
        String interval = intervalBox.getValue();
        api.readings(id, from, to, interval).whenComplete((h, ex) -> Platform.runLater(() -> {
            if (ex != null) {
                status.setText("Lỗi: " + messageOf(ex));
                return;
            }
            table.setItems(FXCollections.observableArrayList(h.points()));
            status.setText("Hiển thị %d trong tổng số điểm (tối đa 2000). Sensor: %s, interval: %s."
                .formatted(h.points().size(), id, interval));
        }));
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
