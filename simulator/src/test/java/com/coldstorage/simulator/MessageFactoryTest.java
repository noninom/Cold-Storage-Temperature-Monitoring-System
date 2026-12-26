package com.coldstorage.simulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MessageFactoryTest {

    private static final Instant TS = Instant.parse("2026-12-21T08:30:00.123456789Z");
    private static final Reading READING = new Reading(-18.4, 62.5, false);

    private final MessageFactory factory = new MessageFactory();
    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode parse(String line) throws JsonProcessingException {
        assertFalse(line.contains("\n"), "mỗi message phải nằm trên một dòng");
        return mapper.readTree(line);
    }

    @Test
    void authMatchesProtocol() throws Exception {
        JsonNode message = parse(factory.auth(1, TS, "S-001", "demo-token-s001"));
        assertEquals(1, message.get("v").asInt());
        assertEquals("AUTH", message.get("type").asText());
        assertEquals("1", message.get("id").asText());
        assertTrue(message.get("id").isTextual(), "id phải là chuỗi");
        assertEquals("2026-12-21T08:30:00.123Z", message.get("ts").asText());
        JsonNode payload = message.get("payload");
        assertEquals("S-001", payload.get("sensorId").asText());
        assertEquals("demo-token-s001", payload.get("token").asText());
        assertEquals("simulator/1.0", payload.get("client").asText());
    }

    @Test
    void sensorDataCarriesNumbersAndBooleans() throws Exception {
        JsonNode message = parse(factory.sensorData(7, TS, READING));
        assertEquals("SENSOR_DATA", message.get("type").asText());
        assertEquals("7", message.get("id").asText());
        JsonNode payload = message.get("payload");
        assertTrue(payload.get("temperature").isNumber());
        assertEquals(-18.4, payload.get("temperature").asDouble(), 1e-9);
        assertTrue(payload.get("humidity").isNumber());
        assertTrue(payload.get("doorOpen").isBoolean());
        assertFalse(payload.get("doorOpen").asBoolean());
    }

    @Test
    void heartbeatHasEmptyPayloadObject() throws Exception {
        JsonNode message = parse(factory.heartbeat(3, TS));
        assertEquals("HEARTBEAT", message.get("type").asText());
        assertTrue(message.get("payload").isObject());
        assertEquals(0, message.get("payload").size());
    }

    @Test
    void timestampWithoutFractionIsStillIsoUtc() throws Exception {
        JsonNode message = parse(factory.heartbeat(1, Instant.parse("2026-12-21T08:30:00Z")));
        assertEquals(Instant.parse("2026-12-21T08:30:00Z"), Instant.parse(message.get("ts").asText()));
    }

    @Test
    void badJsonIsNotJson() {
        String line = factory.bad(BadKind.JSON, 2, TS, READING);
        assertThrows(JsonProcessingException.class, () -> mapper.readTree(line));
    }

    @Test
    void badVersionUsesVersionTwo() throws Exception {
        JsonNode message = parse(factory.bad(BadKind.VERSION, 2, TS, READING));
        assertEquals(2, message.get("v").asInt());
        assertEquals("SENSOR_DATA", message.get("type").asText());
    }

    @Test
    void badTypeUsesUnknownType() throws Exception {
        JsonNode message = parse(factory.bad(BadKind.TYPE, 2, TS, READING));
        assertEquals(1, message.get("v").asInt());
        assertEquals("FOO", message.get("type").asText());
    }

    @Test
    void badRangeSendsTemperatureOutOfRange() throws Exception {
        JsonNode message = parse(factory.bad(BadKind.RANGE, 2, TS, READING));
        assertEquals("SENSOR_DATA", message.get("type").asText());
        assertEquals(75.0, message.get("payload").get("temperature").asDouble(), 1e-9);
    }

    @Test
    void badKindParsesCaseInsensitively() {
        assertEquals(BadKind.RANGE, BadKind.parse(" Range "));
        assertThrows(IllegalArgumentException.class, () -> BadKind.parse("nope"));
    }
}
