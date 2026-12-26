package com.coldstorage.client.api;

import com.coldstorage.client.model.Alert;
import com.coldstorage.client.model.DashboardSummary;
import com.coldstorage.client.model.LoginResponse;
import com.coldstorage.client.model.Page;
import com.coldstorage.client.model.ReadingHistory;
import com.coldstorage.client.model.Sensor;
import com.coldstorage.client.model.ThresholdDetail;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** Đọc các JSON mẫu từ docs/API.md trong client/src/main/resources/fake/ bằng Jackson + JavaTimeModule. */
final class FakeDataResources {
    private final ObjectMapper mapper = new ObjectMapper()
        .registerModule(new JavaTimeModule())
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    <T> T read(String name, Class<T> type) {
        try (InputStream in = open(name)) {
            return mapper.readValue(in, type);
        } catch (IOException e) {
            throw new IllegalStateException("Không đọc được resource giả: " + name, e);
        }
    }

    <T> T read(String name, TypeReference<T> type) {
        try (InputStream in = open(name)) {
            return mapper.readValue(in, type);
        } catch (IOException e) {
            throw new IllegalStateException("Không đọc được resource giả: " + name, e);
        }
    }

    private InputStream open(String name) {
        InputStream in = FakeDataResources.class.getResourceAsStream("/fake/" + name);
        if (in == null) {
            throw new IllegalStateException("Thiếu resource giả: /fake/" + name);
        }
        return in;
    }

    List<Sensor> sensors() {
        return read("sensors.json", new TypeReference<Page<Sensor>>() {}).items();
    }

    List<Alert> alerts() {
        return read("alerts.json", new TypeReference<Page<Alert>>() {}).items();
    }

    LoginResponse login() {
        return read("login.json", LoginResponse.class);
    }

    ReadingHistory readings() {
        return read("readings.json", ReadingHistory.class);
    }

    ThresholdDetail threshold() {
        return read("threshold.json", ThresholdDetail.class);
    }

    DashboardSummary summary() {
        return read("summary.json", DashboardSummary.class);
    }
}
