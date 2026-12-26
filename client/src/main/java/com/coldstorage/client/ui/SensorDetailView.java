package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.Reading;
import com.coldstorage.client.model.ReadingPoint;
import com.coldstorage.client.model.Sensor;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

/** Màn 03 - Chi tiết cảm biến (Stitch 03): thẻ thông tin, biểu đồ nhiệt độ theo mốc giờ thật, bảng 5 số đo gần nhất. */
public final class SensorDetailView {
    private final DashboardApi api;
    private final ComboBox<Sensor> sensorBox = new ComboBox<>();
    private final Label infoLine = new Label();
    private final Label tempNow = new Label("--");
    private final Label tempRange = new Label();
    private final Label humNow = new Label("--");
    private final Label humRange = new Label();
    private final Label updatedAt = new Label("--");
    private final Label alertsNow = new Label("--");
    private final NumberAxis xAxis = new NumberAxis();
    private final NumberAxis yAxis = new NumberAxis();
    private final LineChart<Number, Number> chart = new LineChart<>(xAxis, yAxis);
    private final TableView<Reading> recent = new TableView<>();
    private final ToggleGroup rangeGroup = new ToggleGroup();
    private final VBox root;
    private String currentRange = "1h qua";

    public SensorDetailView(DashboardApi api) {
        this.api = api;
        Label title = new Label("Chi tiết cảm biến");
        title.getStyleClass().add("h1");

        sensorBox.setConverter(new StringConverter<>() {
            @Override public String toString(Sensor s) { return s == null ? "" : s.id() + " - " + s.name(); }
            @Override public Sensor fromString(String s) { return null; }
        });
        sensorBox.setOnAction(e -> load());
        sensorBox.setPrefWidth(340);

        HBox topBar = new HBox(10, new Label("Chuyển cảm biến"), sensorBox);
        topBar.setAlignment(Pos.CENTER_LEFT);

        HBox cards = new HBox(12,
            infoCard("Nhiệt độ hiện tại", tempNow, tempRange),
            infoCard("Độ ẩm hiện tại", humNow, humRange),
            infoCard("Cập nhật gần nhất", updatedAt, new Label("Tần suất: mỗi 10 giây (giả lập)")),
            infoCard("Cảnh báo đang mở", alertsNow, new Label("Nhấn đúp sensor ở Tổng quan để đổi nhanh")));
        cards.getChildren().forEach(n -> HBox.setHgrow(n, Priority.ALWAYS));

        xAxis.setLabel("Thời gian");
        xAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override public String toString(Number v) {
                return Instant.ofEpochSecond(v.longValue()).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("HH:mm"));
            }
            @Override public Number fromString(String s) { return 0; }
        });
        yAxis.setLabel("Nhiệt độ (°C)");
        chart.setTitle("Xu hướng nhiệt độ");
        chart.setLegendVisible(true);
        chart.setCreateSymbols(false);
        chart.setAnimated(false);

        HBox rangeBar = new HBox(8, rangeButton("1h qua", 3600, "raw"),
            rangeButton("6h qua", 21600, "1m"), rangeButton("24h qua", 86400, "5m"),
            rangeButton("7 ngày qua", 7 * 86400, "1h"));
        Label rangeHint = new Label("Khoảng dài dùng interval 1m/5m/1h để tối đa 2000 điểm (docs/API.md).");
        rangeHint.getStyleClass().add("muted");

        buildRecentTable();

        VBox chartCard = new VBox(10, new Label("Biểu đồ nhiệt độ"), rangeBar, chart, rangeHint);
        chartCard.getStyleClass().add("card");
        chartCard.setPadding(new Insets(16));

        Label recentTitle = new Label("Bảng số đo gần đây (5 bản ghi mới nhất)");
        recentTitle.getStyleClass().add("h2");
        VBox recentCard = new VBox(10, recentTitle, recent);
        recentCard.getStyleClass().add("card");
        recentCard.setPadding(new Insets(16));

        root = new VBox(14, title, topBar, infoLine, cards, chartCard, recentCard);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("screen");
    }

    private ToggleButton rangeButton(String label, long seconds, String interval) {
        ToggleButton b = new ToggleButton(label);
        b.setToggleGroup(rangeGroup);
        b.getStyleClass().add("range-btn");
        if ("1h qua".equals(label)) {
            b.setSelected(true);
        }
        b.setOnAction(e -> {
            currentRange = label;
            loadRange(seconds, interval);
        });
        b.setUserData(new long[]{seconds});
        b.setId(interval);
        return b;
    }

    private VBox infoCard(String caption, Label value, Label sub) {
        value.getStyleClass().add("stat-value-sm");
        sub.getStyleClass().add("muted");
        sub.setWrapText(true);
        if (sub.getText() == null) {
            sub.setText("");
        }
        VBox box = new VBox(4, new Label(caption), value, sub);
        box.getStyleClass().add("card");
        box.setPadding(new Insets(14));
        return box;
    }

    @SuppressWarnings("unchecked")
    private void buildRecentTable() {
        recent.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        recent.setPrefHeight(170);
        TableColumn<Reading, String> t = col("Thời gian", r -> UiFormat.time(r.measuredAt()));
        TableColumn<Reading, String> temp = col("Nhiệt độ (°C)", r -> UiFormat.oneDecimal(r.temperature()));
        TableColumn<Reading, String> hum = col("Độ ẩm (%)", r -> UiFormat.oneDecimal(r.humidity()));
        TableColumn<Reading, String> st = col("Trạng thái", r -> r.doorOpen() ? "Cửa mở" : "Đóng cửa");
        recent.getColumns().setAll(t, temp, hum, st);
    }

    private TableColumn<Reading, String> col(String title, java.util.function.Function<Reading, String> fn) {
        TableColumn<Reading, String> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new SimpleStringProperty(fn.apply(d.getValue())));
        return c;
    }

    public VBox getRoot() {
        return root;
    }

    public void selectSensor(String sensorId) {
        if (sensorId == null) {
            return;
        }
        load(() -> {
            sensorBox.getItems().stream().filter(s -> s.id().equals(sensorId)).findFirst()
                .ifPresent(sensorBox::setValue);
            load();
        });
    }

    public void load() {
        load(() -> {
            if (sensorBox.getValue() == null && !sensorBox.getItems().isEmpty()) {
                sensorBox.setValue(sensorBox.getItems().get(0));
            }
            loadRangeFromSelection();
        });
    }

    private void load(Runnable afterSensors) {
        api.sensors().whenComplete((sensors, ex) -> Platform.runLater(() -> {
            if (ex != null) {
                infoLine.setText("Lỗi tải danh sách cảm biến: " + messageOf(ex));
                return;
            }
            Sensor keep = sensorBox.getValue();
            sensorBox.getItems().setAll(sensors);
            Sensor target = sensors.stream()
                .filter(s -> keep != null && s.id().equals(keep.id()))
                .findFirst()
                .orElse(sensors.isEmpty() ? null : sensors.get(0));
            sensorBox.setValue(target);
            afterSensors.run();
        }));
    }

    private void loadRangeFromSelection() {
        ToggleButton sel = (ToggleButton) rangeGroup.getSelectedToggle();
        long seconds = 3600;
        String interval = "raw";
        if (sel != null) {
            seconds = ((long[]) sel.getUserData())[0];
            interval = sel.getId();
        }
        loadRange(seconds, interval);
    }

    private void loadRange(long seconds, String interval) {
        Sensor selected = sensorBox.getValue();
        if (selected == null) {
            return;
        }
        String id = selected.id();
        Instant to = Instant.now();
        Instant from = to.minusSeconds(seconds);
        api.sensor(id).thenCombine(api.readings(id, from, to, interval),
            (sensor, hist) -> new DetailData(sensor, hist))
            .whenComplete((data, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    infoLine.setText("Lỗi: " + messageOf(ex));
                    return;
                }
                render(data.sensor(), data.history(), from, to);
            }));
    }

    private void render(Sensor s, com.coldstorage.client.model.ReadingHistory hist,
                        Instant from, Instant to) {
        infoLine.setText("%s — %s | Khu vực: %s | Trạng thái: %s | Ngưỡng cho phép: %s đến %s"
            .formatted(s.id(), s.name(), s.location(), s.status(),
                UiFormat.temp(s.threshold().minTemp()), UiFormat.temp(s.threshold().maxTemp())));
        tempNow.setText(s.latestReading() == null ? "--" : UiFormat.temp(s.latestReading().temperature()));
        humNow.setText(s.latestReading() == null ? "--" : UiFormat.hum(s.latestReading().humidity()));
        updatedAt.setText(UiFormat.time(s.lastSeenAt()));
        alertsNow.setText(s.activeAlertCount() + " cảnh báo");

        XYChart.Series<Number, Number> tempSeries = new XYChart.Series<>();
        tempSeries.setName("Nhiệt độ (°C)");
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        double sum = 0;
        double hMin = Double.MAX_VALUE;
        double hMax = -Double.MAX_VALUE;
        double hSum = 0;
        for (ReadingPoint p : hist.points()) {
            tempSeries.getData().add(new XYChart.Data<>(p.ts().getEpochSecond(), p.temperature()));
            min = Math.min(min, p.temperature());
            max = Math.max(max, p.temperature());
            sum += p.temperature();
            hMin = Math.min(hMin, p.humidity());
            hMax = Math.max(hMax, p.humidity());
            hSum += p.humidity();
        }
        chart.getData().setAll(tempSeries);
        xAxis.setAutoRanging(false);
        xAxis.setLowerBound(from.getEpochSecond());
        xAxis.setUpperBound(to.getEpochSecond());
        xAxis.setTickUnit(Math.max(60, (to.getEpochSecond() - from.getEpochSecond()) / 6.0));
        if (!hist.points().isEmpty()) {
            yAxis.setAutoRanging(false);
            double lo = Math.min(min, s.threshold().minTemp()) - 1;
            double hi = Math.max(max, s.threshold().maxTemp()) + 1;
            yAxis.setLowerBound(Math.floor(lo));
            yAxis.setUpperBound(Math.ceil(hi));
            yAxis.setTickUnit(Math.max(1, (hi - lo) / 6));
            int n = hist.points().size();
            tempRange.setText("Thấp: %s | TB: %s | Cao: %s".formatted(
                UiFormat.temp(min), UiFormat.temp(sum / n), UiFormat.temp(max)));
            humRange.setText("Thấp: %s | TB: %s | Cao: %s".formatted(
                UiFormat.hum(hMin), UiFormat.hum(hSum / n), UiFormat.hum(hMax)));
            chart.setTitle("Xu hướng nhiệt độ (" + currentRange + ", " + n + " điểm)");
            List<Reading> last = new ArrayList<>();
            List<ReadingPoint> pts = hist.points();
            for (int i = pts.size() - 1; i >= 0 && last.size() < 5; i--) {
                ReadingPoint p = pts.get(i);
                last.add(new Reading(p.temperature(), p.humidity(), false, p.ts()));
            }
            recent.setItems(FXCollections.observableArrayList(last));
        }
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private record DetailData(Sensor sensor, com.coldstorage.client.model.ReadingHistory history) {}
}
