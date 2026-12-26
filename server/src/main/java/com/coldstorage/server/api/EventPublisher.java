package com.coldstorage.server.api;

import java.util.Map;

/**
 * Cổng phát sự kiện realtime tới các WebSocket client (docs/API.md mục 4).
 * Phần TCP/Alert của server gọi {@code publish} sau khi lưu DB:
 * <pre>
 * publisher.publish("reading.new", Map.of("sensorId", id, "temperature", t, ...));
 * </pre>
 * Không bao giờ chặn người gọi và không ném exception.
 */
public interface EventPublisher {

    /** event: reading.new | sensor.status | alert.raised | alert.updated. */
    void publish(String event, Map<String, Object> data);

    EventPublisher NOOP = (event, data) -> { };
}
