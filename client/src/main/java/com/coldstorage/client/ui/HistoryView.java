package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.ReadingPoint;
import com.coldstorage.client.model.Sensor;
import com.coldstorage.client.model.Threshold;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/** Màn 04 - Lịch sử số đo (Stitch 04): lọc sensor/thời gian/interval, badge trạng thái, xuất CSV. */
public final class HistoryView {
    private final DashboardApi api;
    private final ComboBox<String> sensorBox = new ComboBox<>();
    private final ComboBox<String> intervalBox = new ComboBox<>(
        FXCollections.observableArrayList("raw", "1m", "5m", "1h"));
    private final DatePicker fromPicker = new DatePicker(LocalDate.now().minusDays(1));
    private final DatePicker toPicker = new DatePicker(LocalDate.now());
    private final ToggleGroup quickRangeGroup = new ToggleGroup();
    private final TableView<ReadingPoint> table = new TableView<>();
    private final Label status = new Label();
    private final VBox root;
    private final Map<String, Threshold> thresholdsBySensor = new HashMap<>();
    private Instant quickFrom;
    private Instant quickTo;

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
        table.getColumns().add(statusColumn());
        table.setPlaceholder(new Label("Chưa có dữ liệu. Hãy chọn bộ lọc rồi nhấn Áp dụng."));
        table.setPrefHeight(420);

        Button load = new Button("Áp dụng");
        load.getStyleClass().add("primary");
        load.setOnAction(e -> {
            quickRangeGroup.selectToggle(null);
            quickFrom = null;
            quickTo = null;
            fetchReadings();
        });
        Button clear = new Button("Xóa bộ lọc");
        clear.setOnAction(e -> {
            intervalBox.setValue("5m");
            fromPicker.setValue(LocalDate.now().minusDays(1));
            toPicker.setValue(LocalDate.now());
            quickRangeGroup.selectToggle(null);
            quickFrom = null;
            quickTo = null;
            fetchReadings();
        });
        Button exportCsv = new Button("Xuất CSV");
        exportCsv.setOnAction(e -> exportCsv());

        HBox quickBar = new HBox(8,
            new Label("Mốc nhanh:"),
            quickButton("1h", 3600, "raw"),
            quickButton("6h", 21600, "1m"),
            quickButton("24h", 86400, "5m"),
            quickButton("7d", 7 * 86400L, "1h"));
        quickBar.setAlignment(Pos.CENTER_LEFT);

        // FlowPane tự xuống dòng khi cửa sổ hẹp, không còn bị rút gọn thành "Cảm bi...", "Áp dụ...".
        FlowPane bar = new FlowPane(8, 8, new Label("Cảm biến"), sensorBox, new Label("Từ"), fromPicker,
            new Label("Đến"), toPicker, new Label("Interval"), intervalBox, load, clear, exportCsv);
        bar.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(12, quickBar, bar, status, table);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(16));
        VBox.setVgrow(table, Priority.ALWAYS);
        VBox.setVgrow(card, Priority.ALWAYS);

        Label source = new Label(
            "Nguồn: REST GET /sensors/{id}/readings (tối đa 2000 điểm/lần gọi). Khoảng dài hãy dùng 1m/5m/1h.");
        source.getStyleClass().add("muted");

        root = new VBox(14, title, card, source);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("screen");
    }

    private ToggleButton quickButton(String label, long seconds, String suggestedInterval) {
        ToggleButton b = new ToggleButton(label);
        b.setToggleGroup(quickRangeGroup);
        b.getStyleClass().add("range-btn");
        b.setOnAction(e -> {
            quickTo = Instant.now();
            quickFrom = quickTo.minusSeconds(seconds);
            fromPicker.setValue(quickFrom.atZone(ZoneId.systemDefault()).toLocalDate());
            toPicker.setValue(quickTo.atZone(ZoneId.systemDefault()).toLocalDate());
            intervalBox.setValue(suggestedInterval);
            fetchReadings();
        });
        return b;
    }

    private TableColumn<ReadingPoint, String> statusColumn() {
        TableColumn<ReadingPoint, String> c = new TableColumn<>("Trạng thái");
        c.setCellValueFactory(d -> new SimpleStringProperty(evaluateStatus(d.getValue())));
        c.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Label badge = new Label(item);
                badge.getStyleClass().addAll("badge", switch (item) {
                    case "CRITICAL" -> "badge-critical";
                    case "WARNING" -> "badge-warning";
                    default -> "badge-normal";
                });
                setGraphic(badge);
                setText(null);
            }
        });
        return c;
    }

    private String evaluateStatus(ReadingPoint p) {
        Threshold t = thresholdsBySensor.get(sensorBox.getValue());
        if (t == null) {
            return "NORMAL";
        }
        // Dùng min/max của từng mốc: giá trị trung bình sẽ che mất đợt vượt ngưỡng ngắn.
        double low = p.minTemp();
        double high = p.maxTemp();
        if (low < t.minTemp() - 1.5 || high > t.maxTemp() + 1.5) {
            return "CRITICAL";
        }
        if (low < t.minTemp() || high > t.maxTemp()) {
            return "WARNING";
        }
        return "NORMAL";
    }

    private TableColumn<ReadingPoint, String> col(
        String title, java.util.function.Function<ReadingPoint, String> fn) {
        TableColumn<ReadingPoint, String> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new SimpleStringProperty(fn.apply(d.getValue())));
        return c;
    }

    public VBox getRoot() {
        return root;
    }

    public void load() {
        // Luôn nạp lại danh sách sensor để badge trạng thái dùng ngưỡng mới nhất (ngưỡng có thể vừa được sửa).
        api.sensors().whenComplete((sensors, ex) -> Platform.runLater(() -> {
            if (ex != null) {
                status.setText("Lỗi tải sensor: " + messageOf(ex));
                return;
            }
            thresholdsBySensor.clear();
            for (Sensor s : sensors) {
                if (s.threshold() != null) {
                    thresholdsBySensor.put(s.id(), s.threshold());
                }
            }
            if (sensorBox.getItems().isEmpty() && !sensors.isEmpty()) {
                sensorBox.getItems().setAll(sensors.stream().map(Sensor::id).toList());
                sensorBox.setValue(sensors.get(0).id());
            }
            fetchReadings();
        }));
    }

    private void fetchReadings() {
        String id = sensorBox.getValue();
        if (id == null) {
            return;
        }
        Instant from = quickFrom != null ? quickFrom
            : (fromPicker.getValue() == null ? LocalDate.now().minusDays(1) : fromPicker.getValue())
                .atStartOfDay(ZoneId.systemDefault()).toInstant();
        Instant to = quickTo != null ? quickTo
            : (toPicker.getValue() == null ? LocalDate.now() : toPicker.getValue())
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

    private void exportCsv() {
        List<ReadingPoint> items = table.getItems();
        if (items == null || items.isEmpty()) {
            status.setText("Không có dữ liệu để xuất CSV.");
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Xuất lịch sử số đo ra CSV");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV files (*.csv)", "*.csv"));
        String sensorId = sensorBox.getValue() == null ? "sensor" : sensorBox.getValue();
        chooser.setInitialFileName("history-" + sensorId + ".csv");
        File file = chooser.showSaveDialog(root.getScene() == null ? null : root.getScene().getWindow());
        if (file == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF'); // UTF-8 BOM để Excel mở tiếng Việt không lỗi font
        sb.append("Thoi gian,Nhiet do TB (C),Min (C),Max (C),Do am (%),So mau,Trang thai\n");
        for (ReadingPoint p : items) {
            sb.append(UiFormat.time(p.ts())).append(',')
                .append(UiFormat.oneDecimal(p.temperature())).append(',')
                .append(UiFormat.oneDecimal(p.minTemp())).append(',')
                .append(UiFormat.oneDecimal(p.maxTemp())).append(',')
                .append(UiFormat.oneDecimal(p.humidity())).append(',')
                .append(p.count()).append(',')
                .append(evaluateStatus(p)).append('\n');
        }
        try {
            Files.writeString(file.toPath(), sb.toString(), StandardCharsets.UTF_8);
            status.setText("Đã xuất %d dòng ra %s".formatted(items.size(), file.getName()));
        } catch (IOException ex) {
            status.setText("Lỗi ghi file CSV: " + ex.getMessage());
        }
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
