package com.coldstorage.client.model;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

class ModelJsonTest {
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test void parsesSensorJsonFromApiDoc() throws Exception {
        String json = "{\"id\":\"S-001\",\"name\":\"Kho đông A\",\"location\":\"Kho đông A, góc trái\",\"status\":\"ONLINE\",\"enabled\":true,"
            + "\"lastSeenAt\":\"2026-12-21T08:30:02Z\",\"latestReading\":{\"temperature\":-18.4,\"humidity\":62.5,\"doorOpen\":false,\"measuredAt\":\"2026-12-21T08:30:00Z\"},"
            + "\"threshold\":{\"minTemp\":-25.0,\"maxTemp\":-15.0,\"breachCount\":2,\"hysteresis\":0.5},\"activeAlertCount\":0}";
        Sensor s = mapper.readValue(json, Sensor.class);
        assertEquals("S-001", s.id()); assertEquals(Sensor.Status.ONLINE, s.status());
        assertEquals(-18.4, s.latestReading().temperature());
    }
    @Test void parsesAlertAndReadingHistoryAndRealtimePayloads() throws Exception {
        var page = mapper.readValue("{\"items\":[{\"id\":12,\"sensorId\":\"S-001\",\"type\":\"HIGH_TEMP\",\"severity\":\"WARNING\",\"status\":\"ACTIVE\",\"message\":\"x\",\"reason\":null,\"value\":-12.5,\"threshold\":-15.0,\"raisedAt\":\"2026-12-21T08:29:58Z\",\"acknowledgedAt\":null,\"acknowledgedBy\":null,\"resolvedAt\":null}],\"page\":1,\"size\":50,\"total\":1}",
            new TypeReference<Page<Alert>>() {});
        assertEquals(Alert.Type.HIGH_TEMP, page.items().get(0).type());
        var hist = mapper.readValue("{\"sensorId\":\"S-001\",\"interval\":\"5m\",\"from\":\"2026-12-21T07:30:00Z\",\"to\":\"2026-12-21T08:30:00Z\",\"points\":[{\"ts\":\"2026-12-21T07:30:00Z\",\"temperature\":-18.2,\"minTemp\":-18.9,\"maxTemp\":-17.5,\"humidity\":61.8,\"count\":150}]}",
            ReadingHistory.class);
        assertEquals(150, hist.points().get(0).count());
        var ev = mapper.readValue("{\"sensorId\":\"S-001\",\"temperature\":-18.4,\"humidity\":62.5,\"doorOpen\":false,\"measuredAt\":\"2026-12-21T08:30:00Z\"}",
            RealtimeEvents.ReadingNew.class);
        assertEquals(-18.4, ev.temperature());
        var st = mapper.readValue("{\"sensorId\":\"S-004\",\"status\":\"OFFLINE\",\"lastSeenAt\":\"2026-12-21T08:12:40Z\"}",
            RealtimeEvents.SensorStatus.class);
        assertEquals(Sensor.Status.OFFLINE, st.status());
    }
}
