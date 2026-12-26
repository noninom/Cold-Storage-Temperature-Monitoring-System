package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.Sensor;
import com.coldstorage.client.model.UpdateThresholdRequest;
import com.coldstorage.client.model.User;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

public final class ThresholdView {
    private final DashboardApi api;
    private final User user;
    private final ComboBox<String> sensorBox = new ComboBox<>();
    private final TextField minF = new TextField();
    private final TextField maxF = new TextField();
    private final TextField breachF = new TextField("2");
    private final TextField hystF = new TextField("0.5");
    private final Label status = new Label();
    private final Button save = new Button("Lưu ngưỡng");
    private final VBox root;

    public ThresholdView(DashboardApi api, User user) {
        this.api = api;
        this.user = user;
        Button load = new Button("Tải ngưỡng hiện tại");
        load.setOnAction(e -> load());
        save.setOnAction(e -> save());
        save.setDisable(user.role() != User.Role.ADMIN);
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.addRow(0, new Label("Ngưỡng dưới (°C)"), minF);
        grid.addRow(1, new Label("Ngưỡng trên (°C)"), maxF);
        grid.addRow(2, new Label("Số lần vượt liên tiếp"), breachF);
        grid.addRow(3, new Label("Hysteresis"), hystF);
        String note = user.role() == User.Role.ADMIN
            ? "Bạn là ADMIN — có thể lưu."
            : "VIEWER chỉ xem, không sửa được (403).";
        root = new VBox(12, new Label("Cấu hình ngưỡng nhiệt độ"),
            new HBox(10, new Label("Sensor"), sensorBox, load), grid, save, status, new Label(note));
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
                    status.setText("Lỗi tải danh sách sensor: " + messageOf(ex));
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
        api.threshold(id).whenComplete((t, ex) -> Platform.runLater(() -> {
            if (ex != null) {
                status.setText("Lỗi: " + messageOf(ex));
                return;
            }
            minF.setText(String.valueOf(t.minTemp()));
            maxF.setText(String.valueOf(t.maxTemp()));
            breachF.setText(String.valueOf(t.breachCount()));
            hystF.setText(String.valueOf(t.hysteresis()));
            status.setText("Đã tải ngưỡng " + t.sensorId() + ", cập nhật " + t.updatedAt());
        }));
    }

    private void save() {
        String id = sensorBox.getValue();
        if (id == null) {
            status.setText("Chưa chọn cảm biến.");
            return;
        }
        UpdateThresholdRequest req;
        try {
            req = new UpdateThresholdRequest(Double.parseDouble(minF.getText()),
                Double.parseDouble(maxF.getText()), Integer.parseInt(breachF.getText()),
                Double.parseDouble(hystF.getText()));
            req.validate();
        } catch (Exception ex) {
            status.setText("Kiểm tra hợp lệ: " + ex.getMessage());
            return;
        }
        api.updateThreshold(id, req).whenComplete((t, ex) -> Platform.runLater(() -> {
            if (ex != null) {
                status.setText("Lỗi lưu: " + messageOf(ex));
                return;
            }
            status.setText("Đã lưu ngưỡng mới.");
        }));
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
