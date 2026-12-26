package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.ReadingPoint;
import com.coldstorage.client.model.Sensor;
import java.time.Instant;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

public final class HistoryView {
    private final DashboardApi api;
    private final ComboBox<String> sensorBox = new ComboBox<>();
    private final ComboBox<String> intervalBox = new ComboBox<>(
        FXCollections.observableArrayList("raw", "1m", "5m", "1h"));
    private final TableView<ReadingPoint> table = new TableView<>();
    private final Label status = new Label();
    private final VBox root;

    public HistoryView(DashboardApi api) {
        this.api = api;
        intervalBox.setValue("5m");
        table.getColumns().add(col("Thời gian", ReadingPoint::ts));
        table.getColumns().add(col("Nhiệt độ TB (°C)", ReadingPoint::temperature));
        table.getColumns().add(col("Min (°C)", ReadingPoint::minTemp));
        table.getColumns().add(col("Max (°C)", ReadingPoint::maxTemp));
        table.getColumns().add(col("Độ ẩm (%)", ReadingPoint::humidity));
        table.getColumns().add(col("Số mẫu", ReadingPoint::count));
        Button load = new Button("Tải lịch sử");
        load.setOnAction(e -> load());
        HBox bar = new HBox(10, new Label("Sensor"), sensorBox, new Label("Interval"), intervalBox, load);
        root = new VBox(12, new Label("Lịch sử số đo"), bar, status, table);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("screen");
        VBox.setVgrow(table, Priority.ALWAYS);
    }

    @SuppressWarnings("unchecked")
    private TableColumn<ReadingPoint, Object> col(String title, java.util.function.Function<ReadingPoint, Object> fn) {
        TableColumn<ReadingPoint, Object> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new javafx.beans.property.SimpleObjectProperty<>(fn.apply(d.getValue())));
        c.setPrefWidth(150);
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
        Instant from = to.minusSeconds(86400);
        api.readings(id, from, to, intervalBox.getValue())
            .whenComplete((h, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    status.setText("Lỗi: " + messageOf(ex));
                    return;
                }
                table.setItems(FXCollections.observableArrayList(h.points()));
                status.setText("%d điểm (tối đa 2000). Dài hạn hãy dùng interval 1h."
                    .formatted(h.points().size()));
            }));
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
