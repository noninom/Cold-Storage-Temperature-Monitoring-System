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
    private String currentInterval = "raw";
    private boolean updatingSensorBox = false;

    public SensorDetailView(DashboardApi api) {
        this.api = api;
        Label title = new Label("Chi tiết cảm biến");
        title.getStyleClass().add("h1");

        sensorBox.setConverter(new StringConverter<>() {
            @Override public String toString(Sensor s) { return s == null ? "" : s.id() + " - " + s.name(); }
            @Override public Sensor fromString(String s) { return null; }
        });
        sensorBox.setOnAction(e -> {
            if (!updatingSensorBox) {
                loadRangeFromSelection();
            }
        });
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

        HBox rangeBar = new HBox(8,
            rangeButton("15m qua", 900, "raw"),
            rangeButton("1h qua", 3600, "raw"),
            rangeButton("6h qua", 21600, "1m"),
            rangeButton("24h qua", 86400, "5m"),
            rangeButton("7 ngày qua", 7 * 86400, "1h"));
        Label rangeHint = new Label("Khoảng dài dùng interval 1m/5m/1h để tối đa 2000 điểm (docs/API.md).");
        rangeHint.getStyleClass().add("muted");

        buildRecentTable();

        VBox chartCard = new VBox(10, new Label("Biểu đồ nhiệt độ"), rangeBar, chart, rangeHint);
        chartCard.getStyleClass().add("card");
        chartCard.setPadding(new Insets(16));
        VBox.setVgrow(chart, Priority.ALWAYS);
        VBox.setVgrow(chartCard, Priority.ALWAYS);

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
            updatingSensorBox = true;
            try {
                sensorBox.getItems().setAll(sensors);
                Sensor target = sensors.stream()
                    .filter(s -> keep != null && s.id().equals(keep.id()))
                    .findFirst()
                    .orElse(sensors.isEmpty() ? null : sensors.get(0));
                sensorBox.setValue(target);
            } finally {
                updatingSensorBox = false;
            }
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
        currentInterval = interval;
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
        XYChart.Series<Number, Number> minSeries = new XYChart.Series<>();
        minSeries.setName("Ngưỡng dưới (" + UiFormat.temp(s.threshold().minTemp()) + ")");
        minSeries.getData().add(new XYChart.Data<>(from.getEpochSecond(), s.threshold().minTemp()));
        minSeries.getData().add(new XYChart.Data<>(to.getEpochSecond(), s.threshold().minTemp()));

        XYChart.Series<Number, Number> maxSeries = new XYChart.Series<>();
        maxSeries.setName("Ngưỡng trên (" + UiFormat.temp(s.threshold().maxTemp()) + ")");
        maxSeries.getData().add(new XYChart.Data<>(from.getEpochSecond(), s.threshold().maxTemp()));
        maxSeries.getData().add(new XYChart.Data<>(to.getEpochSecond(), s.threshold().maxTemp()));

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
        chart.getData().setAll(tempSeries, minSeries, maxSeries);
        styleThresholdSeries(minSeries, "threshold-min");
        styleThresholdSeries(maxSeries, "threshold-max");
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

    private void styleThresholdSeries(XYChart.Series<Number, Number> series, String styleClass) {
        if (series.getNode() != null) {
            series.getNode().getStyleClass().add(styleClass);
        }
    }

    public void onRealtimeReading(com.coldstorage.client.model.RealtimeEvents.ReadingNew e) {
        Sensor selected = sensorBox.getValue();
        if (selected == null || !selected.id().equals(e.sensorId())) {
            return;
        }
        tempNow.setText(UiFormat.temp(e.temperature()));
        humNow.setText(UiFormat.hum(e.humidity()));
        updatedAt.setText(UiFormat.time(e.measuredAt()));

        // Chỉ vẽ thêm điểm thô khi đang xem dữ liệu raw; khoảng 1m/5m/1h là dữ liệu gộp.
        if ("raw".equals(currentInterval) && !chart.getData().isEmpty()) {
            XYChart.Series<Number, Number> tempSeries = chart.getData().get(0);
            long epoch = e.measuredAt().getEpochSecond();
            tempSeries.getData().add(new XYChart.Data<>(epoch, e.temperature()));
            if (epoch > xAxis.getUpperBound()) {
                double span = xAxis.getUpperBound() - xAxis.getLowerBound();
                xAxis.setLowerBound(epoch - span);
                xAxis.setUpperBound(epoch);
                // Bỏ điểm đã trượt khỏi cửa sổ để series không phình mãi khi chạy lâu.
                double lower = epoch - span;
                tempSeries.getData().removeIf(d -> d.getXValue().doubleValue() < lower);
                // Kéo dài 2 đường ngưỡng theo trục X mới
                for (int i = 1; i < chart.getData().size(); i++) {
                    var s = chart.getData().get(i);
                    if (s.getData().size() >= 2) {
                        s.getData().get(0).setXValue(epoch - span);
                        s.getData().get(1).setXValue(epoch);
                    }
                }
            }
        }

        List<Reading> updated = new ArrayList<>(recent.getItems());
        updated.add(0, new Reading(e.temperature(), e.humidity(), e.doorOpen(), e.measuredAt()));
        if (updated.size() > 5) {
            updated = updated.subList(0, 5);
        }
        recent.setItems(FXCollections.observableArrayList(updated));
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private record DetailData(Sensor sensor, com.coldstorage.client.model.ReadingHistory history) {}
}
