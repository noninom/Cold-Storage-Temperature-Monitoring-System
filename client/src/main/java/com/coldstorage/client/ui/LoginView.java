package com.coldstorage.client.ui;

import com.coldstorage.client.config.ClientPreferences;
import com.coldstorage.client.config.ServerAddress;
import java.util.Optional;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** Màn 01 - Đăng nhập (Stitch 01): card 460px căn giữa, banner lỗi, ô server nhớ bằng Preferences. */
public final class LoginView {
    public interface Handler {
        void onLogin(LoginView view, ServerAddress address, boolean useFake, String username, String password);
    }

    private final TextField serverField = new TextField();
    private final TextField userField = new TextField("admin");
    private final PasswordField passField = new PasswordField();
    private final CheckBox fakeBox = new CheckBox("Dùng dữ liệu giả (không cần server)");
    private final Label errorLabel = new Label();
    private final Button loginButton = new Button("Đăng nhập");
    private boolean busy;
    private final Node root;

    public LoginView(ClientPreferences prefs, Handler handler) {
        serverField.setText(prefs.serverAddress().toString());
        serverField.setPromptText("localhost:8080");
        fakeBox.setSelected(prefs.useFakeData());
        // B1: ô địa chỉ luôn nhập được kể cả khi tick dữ liệu giả (không disable).

        errorLabel.getStyleClass().add("error-banner");
        errorLabel.setWrapText(true);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        Label title = new Label("Hệ thống giám sát nhiệt độ kho lạnh");
        title.getStyleClass().add("title");
        title.setAlignment(Pos.CENTER);
        Label subtitle = new Label("Đăng nhập hệ thống giám sát nội bộ (MVP)");
        subtitle.getStyleClass().add("muted");
        subtitle.setAlignment(Pos.CENTER);

        loginButton.getStyleClass().add("primary");
        loginButton.setMaxWidth(Double.MAX_VALUE);
        loginButton.setOnAction(e -> submit(handler));
        passField.setOnAction(e -> submit(handler));
        userField.setOnAction(e -> submit(handler));
        serverField.setOnAction(e -> submit(handler));

        Label roleNote = new Label("Phân quyền MVP: ADMIN (Toàn quyền) • VIEWER (Chỉ xem)");
        roleNote.getStyleClass().add("muted");
        roleNote.setWrapText(true);

        VBox form = new VBox(10,
            new Label("Đăng nhập tài khoản"), errorLabel,
            fieldLabel("Địa chỉ server"), serverField, fakeBox,
            fieldLabel("Tên đăng nhập"), userField,
            fieldLabel("Mật khẩu"), passField,
            loginButton, roleNote);
        form.getChildren().get(0).getStyleClass().add("h1");
        form.setPadding(new Insets(28));
        form.getStyleClass().add("card");
        form.setMaxWidth(460);

        VBox column = new VBox(10, title, subtitle, form);
        column.setAlignment(Pos.CENTER);
        column.setMaxWidth(520);
        column.setPadding(new Insets(24));

        StackPane pane = new StackPane(column);
        pane.getStyleClass().add("screen");
        pane.setPadding(new Insets(24));
        root = pane;
    }

    private Label fieldLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("field-label");
        return label;
    }

    private void submit(Handler handler) {
        // B4: chặn cả click lẫn Enter gửi lần hai khi đang đăng nhập.
        if (busy) {
            return;
        }
        String username = userField.getText() == null ? "" : userField.getText().trim();
        String password = passField.getText() == null ? "" : passField.getText();
        Optional<String> error = validateLogin(username, password);
        if (error.isPresent()) {
            showError(error.get());
            return;
        }
        ServerAddress address;
        try {
            address = parseServerAddress(serverField.getText());
        } catch (IllegalArgumentException ex) {
            showError(ex.getMessage());
            return;
        }
        clearError();
        setBusy(true);
        handler.onLogin(this, address, fakeBox.isSelected(), username, password);
    }

    public void showError(String message) {
        errorLabel.setText(message == null ? "Đăng nhập thất bại. Vui lòng thử lại." : message);
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);
        setBusy(false);
    }

    public void clearError() {
        errorLabel.setText("");
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);
    }

    public void setBusy(boolean busy) {
        this.busy = busy;
        loginButton.setDisable(busy);
        loginButton.setText(busy ? "Đang đăng nhập..." : "Đăng nhập");
    }

    public Node getRoot() {
        return root;
    }

    /** B1: một đường parse địa chỉ duy nhất cho toàn client; mặc định duy nhất localhost:8080. */
    static ServerAddress parseServerAddress(String text) {
        return ServerAddress.parse(text);
    }

    static Optional<String> validateLogin(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return Optional.of("Vui lòng nhập đầy đủ tên đăng nhập và mật khẩu.");
        }
        return Optional.empty();
    }
}
