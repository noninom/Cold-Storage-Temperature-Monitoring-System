package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.Alert;
import com.coldstorage.client.model.Sensor;
import java.util.List;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/** Màn 05 - Quản lý cảnh báo (Stitch 05): thẻ tổng, bộ lọc 2 hàng rõ ràng, bảng + panel chi tiết. */
public final class AlertsView {
    private final DashboardApi api;
    private final ComboBox<String> statusBox = new ComboBox<>(FXCollections.observableArrayList("Tất cả", "Chưa ACK", "Đã ACK"));
    private final ComboBox<String> severityBox = new ComboBox<>(FXCollections.observableArrayList("Tất cả mức độ", "CRITICAL", "WARNING"));
    private final ComboBox<String> typeBox = new ComboBox<>(FXCollections.observableArrayList("Tất cả loại", "HIGH_TEMP", "LOW_TEMP", "SENSOR_OFFLINE", "DATA_ANOMALY"));
    private final ComboBox<String> sensorBox = new ComboBox<>();
    private final TableView<Alert> table = new TableView<>();
    private final Label status = new Label();
    private final Label detailTitle = new Label("Chưa chọn cảnh báo");
    private final Label detailBody = new Label("Chọn một dòng trong bảng để xem chi tiết tại đây.");
    private final Button ackBtn = new Button("Xác nhận đã xử lý (ACK)");
    private final Label statTotal = new Label("-");
    private final Label statCritical = new Label("-");
    private final Label statWarning = new Label("-");
    private final Label statOffline = new Label("-");
    private final VBox root;
    private List<Alert> allOpen = List.of();
    private Alert selected;

    public AlertsView(DashboardApi api) {
        this.api = api;
        statusBox.setValue("Tất cả");
        severityBox.setValue("Tất cả mức độ");
        typeBox.setValue("Tất cả loại");
        sensorBox.setPrefWidth(200);

        Label title = new Label("Quản lý cảnh báo");
        title.getStyleClass().add("h1");
        Label subtitle = new Label("Theo dõi, lọc và xác nhận (ACK) các cảnh báo đang mở. Chỉ ADMIN mới ACK được.");
        subtitle.getStyleClass().add("muted");

        HBox stats = new HBox(12,
            statCard("Tổng cảnh báo đang mở", statTotal),
            statCard("CRITICAL", statCritical),
            statCard("WARNING", statWarning),
            statCard("Sensor Offline", statOffline));
        stats.getChildren().forEach(n -> HBox.setHgrow(n, Priority.ALWAYS));

        buildTable();
        table.getSelectionModel().selectedItemProperty().addListener((o, oldV, newV) -> showDetail(newV));

        Button apply = new Button("Áp dụng bộ lọc");
        apply.getStyleClass().add("primary");
        apply.setOnAction(e -> refresh());
        Button reset = new Button("Đặt lại bộ lọc");
        reset.setOnAction(e -> {
            statusBox.setValue("Tất cả");
            severityBox.setValue("Tất cả mức độ");
            typeBox.setValue("Tất cả loại");
            sensorBox.setValue("Tất cả cảm biến");
            refresh();
        });

        GridPane filters = new GridPane();
        filters.setHgap(10);
        filters.setVgap(10);
        filters.add(field("Trạng thái ACK", statusBox), 0, 0);
        filters.add(field("Mức độ (Severity)", severityBox), 1, 0);
        filters.add(field("Loại cảnh báo", typeBox), 2, 0);
        filters.add(field("Cảm biến", sensorBox), 3, 0);
        filters.add(new HBox(10, apply, reset), 4, 0);
        filters.getRowConstraints().add(new javafx.scene.layout.RowConstraints());

        ackBtn.getStyleClass().add("primary");
        ackBtn.setMaxWidth(Double.MAX_VALUE);
        ackBtn.setOnAction(e -> acknowledge());

        detailTitle.getStyleClass().add("h2");
        detailBody.setWrapText(true);
        detailBody.getStyleClass().add("detail-text");
        VBox detailCard = new VBox(10, new Label("CHI TIẾT CẢNH BÁO"), detailTitle, detailBody, ackBtn);
        detailCard.getStyleClass().add("card");
        detailCard.setPadding(new Insets(16));
        detailCard.setPrefWidth(340);
        detailCard.setMinWidth(300);

        VBox tableCard = new VBox(10, filters, status, table);
        tableCard.getStyleClass().add("card");
        tableCard.setPadding(new Insets(16));
        VBox.setVgrow(table, Priority.ALWAYS);
        table.setPrefHeight(360);

        HBox bottom = new HBox(12, tableCard, detailCard);
        HBox.setHgrow(tableCard, Priority.ALWAYS);
        VBox.setVgrow(bottom, Priority.ALWAYS);

        VBox content = new VBox(14, title, subtitle, stats, bottom);
        content.setPadding(new Insets(20));
        content.getStyleClass().add("screen");

        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("screen");

        root = new VBox(scroll);
        root.getStyleClass().add("screen");
        VBox.setVgrow(scroll, Priority.ALWAYS);
    }

    private VBox field(String caption, ComboBox<String> box) {
        box.setPrefWidth(185);
        Label l = new Label(caption);
        l.getStyleClass().add("field-label");
        return new VBox(6, l, box);
    }

    private VBox statCard(String caption, Label value) {
        value.getStyleClass().add("stat-value-sm");
        VBox box = new VBox(4, new Label(caption), value);
        box.getStyleClass().add("card");
        box.setPadding(new Insets(14));
        return box;
    }

    @SuppressWarnings("unchecked")
    private void buildTable() {
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getColumns().setAll(
            col("Mã", a -> "#" + a.id(), 65),
            col("Thời gian", a -> UiFormat.time(a.raisedAt()), 145),
            col("Cảm biến", Alert::sensorId, 95),
            col("Mức độ / Loại", a -> a.severity() + " / " + a.type(), 180),
            col("Mô tả sự cố", Alert::message, 300),
            col("Trạng thái", a -> a.status() == Alert.Status.ACTIVE ? "Chưa ACK" : a.status().name(), 120));
        table.setPlaceholder(new Label("Không có cảnh báo phù hợp bộ lọc."));
    }

    private TableColumn<Alert, String> col(String title, java.util.function.Function<Alert, String> fn, double w) {
        TableColumn<Alert, String> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new SimpleStringProperty(fn.apply(d.getValue())));
        c.setPrefWidth(w);
        return c;
    }

    public VBox getRoot() {
        return root;
    }

    public void refresh() {
        api.sensors().thenCombine(
            api.alerts("ACTIVE,ACKNOWLEDGED", null, null, null, null, 1, 100),
            (sensors, page) -> new RefreshData(sensors, page.items()))
            .whenComplete((data, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    status.setText("Lỗi: " + messageOf(ex));
                    return;
                }
                applyData(data);
            }));
    }

    private void applyData(RefreshData data) {
        String currentSensor = sensorBox.getValue();
        sensorBox.getItems().setAll(FXCollections.observableArrayList("Tất cả cảm biến"));
        data.sensors().forEach(s -> sensorBox.getItems().add(s.id()));
        sensorBox.setValue(currentSensor != null && sensorBox.getItems().contains(currentSensor)
            ? currentSensor : "Tất cả cảm biến");

        List<Alert> open = data.alerts();
        allOpen = open;
        statTotal.setText(String.valueOf(open.size()));
        statCritical.setText(String.valueOf(open.stream()
            .filter(a -> a.severity() == Alert.Severity.CRITICAL).count()));
        statWarning.setText(String.valueOf(open.stream()
            .filter(a -> a.severity() == Alert.Severity.WARNING).count()));
        statOffline.setText(String.valueOf(open.stream()
            .filter(a -> a.type() == Alert.Type.SENSOR_OFFLINE).count()));

        String st = statusBox.getValue();
        String sev = severityBox.getValue();
        String ty = typeBox.getValue();
        String sid = sensorBox.getValue();
        List<Alert> filtered = open.stream()
            .filter(a -> st == null || st.equals("Tất cả")
                || (st.equals("Chưa ACK") && a.status() == Alert.Status.ACTIVE)
                || (st.equals("Đã ACK") && a.status() == Alert.Status.ACKNOWLEDGED))
            .filter(a -> sev == null || sev.equals("Tất cả mức độ") || a.severity().name().equals(sev))
            .filter(a -> ty == null || ty.equals("Tất cả loại") || a.type().name().equals(ty))
            .filter(a -> sid == null || sid.equals("Tất cả cảm biến") || a.sensorId().equals(sid))
            .toList();
        table.setItems(FXCollections.observableArrayList(filtered));
        status.setText("Danh sách cảnh báo (%d kết quả)".formatted(filtered.size()));
        if (selected != null) {
            filtered.stream().filter(a -> a.id() == selected.id()).findFirst()
                .ifPresentOrElse(a -> table.getSelectionModel().select(a),
                    () -> selectFirstOrClear(filtered));
        } else {
            selectFirstOrClear(filtered);
        }
    }

    private void selectFirstOrClear(List<Alert> filtered) {
        if (!filtered.isEmpty()) {
            table.getSelectionModel().selectFirst();
        } else {
            selected = null;
            showDetail(null);
        }
    }

    private void showDetail(Alert a) {
        selected = a;
        if (a == null) {
            detailTitle.setText("Chưa chọn cảnh báo");
            detailBody.setText("Chọn một dòng trong bảng để xem chi tiết tại đây.");
            ackBtn.setDisable(true);
            return;
        }
        detailTitle.setText("#" + a.id() + " • " + a.type());
        String extra = a.acknowledgedBy() == null ? ""
            : "\nĐã ACK bởi: " + a.acknowledgedBy() + " lúc " + UiFormat.time(a.acknowledgedAt());
        detailBody.setText(
              "Mức độ: " + a.severity() + "\n"
            + "Cảm biến: " + a.sensorId() + "\n"
            + "Giá trị đo: " + (a.value() == null ? "--" : UiFormat.temp(a.value())) + "\n"
            + "Ngưỡng: " + (a.threshold() == null ? "--" : UiFormat.temp(a.threshold())) + "\n"
            + "Thời gian tạo: " + UiFormat.time(a.raisedAt()) + "\n"
            + "Trạng thái xử lý: " + (a.status() == Alert.Status.ACTIVE ? "Chưa xác nhận (Open)" : a.status().name()) + "\n"
            + "Mô tả: " + a.message() + extra);
        ackBtn.setDisable(a.status() != Alert.Status.ACTIVE);
        ackBtn.setText(a.status() == Alert.Status.ACTIVE ? "Xác nhận đã xử lý (ACK)" : "Đã xử lý");
    }

    private void acknowledge() {
        Alert a = table.getSelectionModel().getSelectedItem();
        if (a == null) {
            return;
        }
        long id = a.id();
        ackBtn.setDisable(true);
        api.acknowledge(id).whenComplete((updated, ex) -> Platform.runLater(() -> {
            if (ex != null) {
                status.setText("Lỗi ACK: " + messageOf(ex));
                ackBtn.setDisable(false);
                return;
            }
            status.setText("Đã ACK cảnh báo #" + id);
            refresh();
        }));
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private record RefreshData(List<Sensor> sensors, List<Alert> alerts) {}
}
