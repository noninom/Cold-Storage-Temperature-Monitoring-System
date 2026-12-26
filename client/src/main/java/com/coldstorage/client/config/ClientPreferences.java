package com.coldstorage.client.config;

import java.util.prefs.Preferences;

/** Lưu địa chỉ server đã dùng gần nhất (java.util.prefs), không lưu mật khẩu/token. */
public final class ClientPreferences {
    private static final String KEY_SERVER = "serverAddress";
    private static final String KEY_FAKE = "useFakeData";
    private final Preferences prefs = Preferences.userNodeForPackage(ClientPreferences.class);

    public ServerAddress serverAddress() {
        String value = prefs.get(KEY_SERVER, ServerAddress.DEFAULT_TEXT);
        try {
            return ServerAddress.parse(value);
        } catch (IllegalArgumentException e) {
            return ServerAddress.parse(ServerAddress.DEFAULT_TEXT);
        }
    }

    public void saveServerAddress(ServerAddress address) {
        prefs.put(KEY_SERVER, address.toString());
    }

    public boolean useFakeData() {
        return prefs.getBoolean(KEY_FAKE, true);
    }

    public void saveUseFakeData(boolean value) {
        prefs.putBoolean(KEY_FAKE, value);
    }
}
