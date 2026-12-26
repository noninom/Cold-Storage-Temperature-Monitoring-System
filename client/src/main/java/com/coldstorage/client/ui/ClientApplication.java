package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.api.FakeDashboardApi;
import com.coldstorage.client.api.HttpDashboardApi;
import com.coldstorage.client.config.ClientPreferences;
import com.coldstorage.client.config.ServerAddress;
import com.coldstorage.client.model.LoginResponse;
import com.coldstorage.client.model.User;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

public final class ClientApplication extends Application {
    private DashboardApi api;
    private final ClientPreferences prefs = new ClientPreferences();

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) {
        stage.setTitle("Cold Storage Monitoring — Desktop Client");
        showLogin(stage);
        stage.show();
    }

    @Override
    public void stop() {
        if (api != null) {
            api.close();
        }
    }

    private void showLogin(Stage stage) {
        TextField serverField = new TextField(prefs.serverAddress().toString());
        serverField.setPromptText("localhost:8080");
        TextField userField = new TextField("admin");
        PasswordField passField = new PasswordField();
        passField.setText("admin123");
        CheckBox fakeBox = new CheckBox("Dùng dữ liệu giả (không cần server)");
        fakeBox.setSelected(prefs.useFakeData());
        Label error = new Label();
        error.setWrapText(true);
        error.getStyleClass().add("error");
        Button loginBtn = new Button("Đăng nhập");
        loginBtn.getStyleClass().add("primary");
        loginBtn.setDefaultButton(true);
        serverField.disableProperty().bind(fakeBox.selectedProperty());

        loginBtn.setOnAction(e -> {
            // Luôn parse & lưu địa chỉ người dùng nhập; tick dữ liệu giả chỉ chọn implementation.
            ServerAddress addr;
            try {
                addr = ServerAddress.parse(serverField.getText());
            } catch (IllegalArgumentException ex) {
                error.setText(ex.getMessage());
                return;
            }
            error.setText("");
            loginBtn.setDisable(true);
            prefs.saveServerAddress(addr);
            prefs.saveUseFakeData(fakeBox.isSelected());
            DashboardApi nextApi = fakeBox.isSelected() ? new FakeDashboardApi() : new HttpDashboardApi(addr);
            nextApi.login(userField.getText(), passField.getText())
                .whenComplete((response, ex) -> Platform.runLater(() -> {
                    loginBtn.setDisable(false);
                    if (ex != null) {
                        error.setText(messageOf(ex));
                        nextApi.close();
                        return;
                    }
                    if (api != null) {
                        api.close();
                    }
                    api = nextApi;
                    showMain(stage, response.user());
                }));
        });

        VBox form = new VBox(10, new Label("Địa chỉ server"), serverField, fakeBox,
            new Label("Tài khoản"), userField, new Label("Mật khẩu"), passField, error, loginBtn);
        form.setPadding(new Insets(32));
        form.getStyleClass().add("card");
        Label title = new Label("Cold Storage Monitor");
        title.getStyleClass().add("title");
        VBox root = new VBox(16, title,
            new Label("Đăng nhập — nhập địa chỉ server trên máy khác khi demo 2 máy"), form);
        root.setAlignment(Pos.CENTER);
        root.setPadding(new Insets(40));
        root.getStyleClass().add("screen");
        Scene scene = new Scene(root, 1100, 750);
        applyCss(scene);
        stage.setScene(scene);
    }

    private String messageOf(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        String msg = cause.getMessage();
        if (msg == null || msg.isBlank()) {
            return "Đăng nhập thất bại. Vui lòng thử lại.";
        }
        return msg.contains("401") || msg.toLowerCase().contains("unauthorized")
            ? "Tên đăng nhập hoặc mật khẩu không chính xác. Vui lòng thử lại."
            : "Không đăng nhập được: " + msg;
    }

    private void showMain(Stage stage, User user) {
        DashboardView dashboard = new DashboardView(api);
        SensorDetailView detail = new SensorDetailView(api);
        HistoryView history = new HistoryView(api);
        AlertsView alerts = new AlertsView(api);
        ThresholdView threshold = new ThresholdView(api, user);
        TabPane tabs = new TabPane(
            new Tab("Tổng quan", dashboard.getRoot()),
            new Tab("Chi tiết cảm biến", detail.getRoot()),
            new Tab("Lịch sử số đo", history.getRoot()),
            new Tab("Cảnh báo", alerts.getRoot()),
            new Tab("Cấu hình ngưỡng", threshold.getRoot()));
        tabs.getTabs().forEach(t -> t.setClosable(false));
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, oldTab, newTab) -> {
            if (newTab == null) {
                return;
            }
            switch (newTab.getText()) {
                case "Tổng quan" -> dashboard.refresh();
                case "Chi tiết cảm biến" -> detail.load();
                case "Lịch sử số đo" -> history.load();
                case "Cảnh báo" -> alerts.refresh();
                case "Cấu hình ngưỡng" -> threshold.load();
                default -> { /* không có thao tác */ }
            }
        });
        Label header = new Label("Cold Storage Monitoring  •  " + user.username() + " (" + user.role() + ")");
        header.getStyleClass().add("header");
        Button logout = new Button("Đăng xuất");
        logout.setOnAction(e -> {
            api.close();
            api = null;
            showLogin(stage);
        });
        HBox top = new HBox(12, header, logout);
        top.setAlignment(Pos.CENTER_RIGHT);
        top.setPadding(new Insets(10));
        BorderPane root = new BorderPane(tabs, top, null, null, null);
        Scene scene = new Scene(root, 1280, 800);
        applyCss(scene);
        stage.setScene(scene);

        api.setOnReadingNew(ev -> Platform.runLater(dashboard::refresh));
        api.setOnSensorStatus(ev -> Platform.runLater(dashboard::refresh));
        api.setOnAlertRaised(a -> Platform.runLater(() -> {
            dashboard.refresh();
            alerts.refresh();
        }));
        api.setOnAlertUpdated(a -> Platform.runLater(() -> {
            dashboard.refresh();
            alerts.refresh();
        }));
        api.startRealtime();
        dashboard.refresh();
    }

    private void applyCss(Scene scene) {
        var url = getClass().getResource("/com/coldstorage/client/ui/app.css");
        if (url != null) {
            scene.getStylesheets().add(url.toExternalForm());
        }
    }
}
