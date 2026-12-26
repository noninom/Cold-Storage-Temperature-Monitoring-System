package com.coldstorage.client.ui;

import com.coldstorage.client.api.DashboardApi;
import com.coldstorage.client.api.FakeDashboardApi;
import com.coldstorage.client.api.HttpDashboardApi;
import com.coldstorage.client.config.ClientPreferences;
import com.coldstorage.client.config.ServerAddress;
import com.coldstorage.client.model.User;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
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
        stage.setMinWidth(1100);
        stage.setMinHeight(700);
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
        LoginView login = new LoginView(prefs, (view, address, useFake, username, password) -> {
            // B1: một đường lưu địa chỉ duy nhất ở đây; LoginView chỉ parse ô host:port.
            prefs.saveServerAddress(address);
            prefs.saveUseFakeData(useFake);
            DashboardApi newApi = useFake ? new FakeDashboardApi() : new HttpDashboardApi(address);
            newApi.login(username, password).whenComplete((res, ex) -> Platform.runLater(() -> {
                if (ex != null) {
                    view.showError(friendly(ex));
                    newApi.close();
                    return;
                }
                if (api != null) {
                    api.close();
                }
                api = newApi;
                showMain(stage, res.user(), useFake);
            }));
        });
        Scene scene = new Scene(new BorderPane(login.getRoot()), 1100, 750);
        applyCss(scene);
        stage.setScene(scene);
    }

    private String friendly(Throwable ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        String m = cause.getMessage();
        if (m == null || m.isBlank()) {
            return "Đăng nhập thất bại. Vui lòng thử lại.";
        }
        return m.contains("401") || m.toLowerCase().contains("unauthorized")
            ? "Tên đăng nhập hoặc mật khẩu không chính xác. Vui lòng thử lại."
            : "Không đăng nhập được: " + m;
    }

    private record NavItem(String label, ToggleButton button) {}

    private void showMain(Stage stage, User user, boolean useFake) {
        DashboardView dashboard = new DashboardView(api);
        SensorDetailView detail = new SensorDetailView(api);
        HistoryView history = new HistoryView(api);
        AlertsView alerts = new AlertsView(api);
        ThresholdView threshold = new ThresholdView(api, user);

        StackPane content = new StackPane(dashboard.getRoot());
        content.getStyleClass().add("screen");
        // B2: tham chiếu màn hình hiện tại để bỏ qua kết quả API trễ nếu đã logout / chuyển màn.
        final Node[] activeScreen = {dashboard.getRoot()};

        ToggleGroup nav = new ToggleGroup();
        java.util.function.Consumer<Node> show = node -> {
            if (activeScreen[0] == node && content.getChildren().contains(node)) {
                return;
            }
            activeScreen[0] = node;
            node.setOpacity(0);
            content.getChildren().setAll(node);
            javafx.animation.FadeTransition fade = new javafx.animation.FadeTransition(
                javafx.util.Duration.millis(180), node);
            fade.setFromValue(0);
            fade.setToValue(1);
            fade.play();
            if (node == dashboard.getRoot()) dashboard.refresh();
            else if (node == detail.getRoot()) detail.load();
            else if (node == history.getRoot()) history.load();
            else if (node == alerts.getRoot()) alerts.refresh();
            else if (node == threshold.getRoot()) threshold.load();
        };
        java.util.List<NavItem> items = new java.util.ArrayList<>();
        java.util.function.BiFunction<String, Node, NavItem> navItem = (label, node) -> {
            ToggleButton b = new ToggleButton(label);
            b.setToggleGroup(nav);
            b.setMaxWidth(Double.MAX_VALUE);
            b.setAlignment(Pos.CENTER_LEFT);
            b.getStyleClass().add("nav-btn");
            b.setOnAction(e -> show.accept(node));
            NavItem it = new NavItem(label, b);
            items.add(it);
            return it;
        };
        navItem.apply("Tổng quan", dashboard.getRoot());
        navItem.apply("Chi tiết cảm biến", detail.getRoot());
        navItem.apply("Lịch sử số đo", history.getRoot());
        navItem.apply("Cảnh báo", alerts.getRoot());
        navItem.apply("Cấu hình ngưỡng", threshold.getRoot());
        items.get(0).button().setSelected(true);

        dashboard.setIsActive(() -> activeScreen[0] == dashboard.getRoot() && api != null);
        dashboard.setOnSensorSelected(id -> {
            detail.selectSensor(id);
            items.get(1).button().setSelected(true);
            show.accept(detail.getRoot());
        });

        Label brand = new Label("Giám sát Kho lạnh");
        brand.getStyleClass().add("sidebar-brand");
        Label brandSub = new Label("TCP → PostgreSQL → REST/WebSocket");
        brandSub.getStyleClass().add("sidebar-sub");
        brandSub.setWrapText(true);

        Label who = new Label(user.username() + "\n" + user.role());
        who.getStyleClass().add("sidebar-user");
        Button logout = new Button("Đăng xuất");
        logout.setMaxWidth(Double.MAX_VALUE);
        logout.setOnAction(e -> {
            activeScreen[0] = null;
            if (api != null) {
                api.close();
            }
            api = null;
            showLogin(stage);
        });

        VBox navBox = new VBox(6);
        items.forEach(it -> navBox.getChildren().add(it.button()));
        VBox sidebar = new VBox(14, brand, brandSub, navBox, who, logout);
        sidebar.setPadding(new Insets(18));
        sidebar.setPrefWidth(230);
        sidebar.getStyleClass().add("sidebar");
        VBox.setVgrow(navBox, Priority.ALWAYS);

        BorderPane root = new BorderPane(content, null, null, null, sidebar);
        Scene scene = new Scene(root, 1280, 800);
        applyCss(scene);
        stage.setScene(scene);

        api.setOnReadingNew(ev -> Platform.runLater(() -> {
            dashboard.onReading(ev);
            detail.onRealtimeReading(ev);
        }));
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
        dashboard.setFakeRealtime(useFake);
        dashboard.refresh();
    }

    private void applyCss(Scene scene) {
        var url = getClass().getResource("/com/coldstorage/client/ui/app.css");
        if (url != null) {
            scene.getStylesheets().add(url.toExternalForm());
        }
    }
}
