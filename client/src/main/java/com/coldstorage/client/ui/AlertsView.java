package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.model.Alert;
import java.util.List;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

public final class AlertsView {
    private final DashboardApi api;
    private final ListView<String> list = new ListView<>();
    private final Label status = new Label();
    private final VBox root;
    private List<Alert> current = List.of();

    public AlertsView(DashboardApi api) {
        this.api = api;
        Button refresh = new Button("Làm mới");
        refresh.setOnAction(e -> refresh());
        Button ack = new Button("Xác nhận đã xử lý (ack)");
        ack.setOnAction(e -> {
            String sel = list.getSelectionModel().getSelectedItem();
            if (sel == null) {
                return;
            }
            long id = Long.parseLong(sel.split(" ")[0].replace("#", ""));
            api.acknowledge(id).whenComplete((updated, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    status.setText("Lỗi ack: " + messageOf(ex));
                    return;
                }
                status.setText("Đã ack cảnh báo #" + id);
                refresh();
            }));
        });
        HBox bar = new HBox(10, refresh, ack);
        root = new VBox(12, new Label("Quản lý cảnh báo"), bar, status, list);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("screen");
        VBox.setVgrow(list, Priority.ALWAYS);
    }

    public VBox getRoot() {
        return root;
    }

    public void refresh() {
        api.alerts("ACTIVE,ACKNOWLEDGED", null, null, null, null, 1, 50)
            .whenComplete((page, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    status.setText("Lỗi: " + messageOf(ex));
                    return;
                }
                current = page.items();
                list.getItems().clear();
                current.forEach(a -> list.getItems().add("#%d [%s/%s] %s — %s (%s)".formatted(
                    a.id(), a.type(), a.severity(), a.sensorId(), a.message(), a.status())));
                status.setText(current.size() + " cảnh báo đang mở");
            }));
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
