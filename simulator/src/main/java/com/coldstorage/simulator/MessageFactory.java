package com.coldstorage.simulator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Dựng các message theo docs/PROTOCOL.md. Mỗi hàm trả về đúng một dòng JSON (chưa có ký tự xuống dòng).
 */
public final class MessageFactory {

    static final String CLIENT_NAME = "simulator/1.0";

    private final ObjectMapper mapper = new ObjectMapper();

    public String auth(long id, Instant ts, String sensorId, String token) {
        ObjectNode message = envelope(1, "AUTH", id, ts);
        ObjectNode payload = message.putObject("payload");
        payload.put("sensorId", sensorId);
        payload.put("token", token);
        payload.put("client", CLIENT_NAME);
        return write(message);
    }

    public String sensorData(long id, Instant ts, Reading reading) {
        return write(sensorDataNode(1, "SENSOR_DATA", id, ts, reading.temperature(), reading));
    }

    public String heartbeat(long id, Instant ts) {
        ObjectNode message = envelope(1, "HEARTBEAT", id, ts);
        message.putObject("payload");
        return write(message);
    }

    public String bad(BadKind kind, long id, Instant ts, Reading reading) {
        return switch (kind) {
            case JSON -> "this is not json {";
            case VERSION -> write(sensorDataNode(2, "SENSOR_DATA", id, ts, reading.temperature(), reading));
            case TYPE -> {
                ObjectNode message = envelope(1, "FOO", id, ts);
                message.putObject("payload");
                yield write(message);
            }
            case RANGE -> write(sensorDataNode(1, "SENSOR_DATA", id, ts, 75.0, reading));
        };
    }

    private ObjectNode sensorDataNode(int version, String type, long id, Instant ts, double temperature, Reading reading) {
        ObjectNode message = envelope(version, type, id, ts);
        ObjectNode payload = message.putObject("payload");
        payload.put("temperature", temperature);
        payload.put("humidity", reading.humidity());
        payload.put("doorOpen", reading.doorOpen());
        return message;
    }

    private ObjectNode envelope(int version, String type, long id, Instant ts) {
        ObjectNode message = mapper.createObjectNode();
        message.put("v", version);
        message.put("type", type);
        message.put("id", Long.toString(id));
        message.put("ts", ts.truncatedTo(ChronoUnit.MILLIS).toString());
        return message;
    }

    private String write(ObjectNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot build JSON", e);
        }
    }
}
