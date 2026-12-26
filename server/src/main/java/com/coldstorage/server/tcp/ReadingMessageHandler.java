package com.coldstorage.server.tcp;

import com.coldstorage.server.protocol.MessageType;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.realtime.NoOpRealtimePublisher;
import com.coldstorage.server.realtime.RealtimePublisher;
import com.coldstorage.server.repository.ReadingRepository;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ReadingMessageHandler
    implements ValidatedMessageHandler {

    private final ReadingRepository readingRepository;
    private static final org.slf4j.Logger LOGGER =
        org.slf4j.LoggerFactory.getLogger(
            ReadingMessageHandler.class
        );

    private final Clock clock;
    private final RealtimePublisher publisher;

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock
    ) {
        this(
            readingRepository,
            clock,
            new NoOpRealtimePublisher()
        );
    }

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock,
        RealtimePublisher publisher
    ) {
        this.readingRepository = readingRepository;
        this.clock = clock;
        this.publisher = publisher;
    }

    @Override
    public void handle(
        String sensorId,
        ProtocolMessage message
    ) throws SQLException {

        if (message.type() == MessageType.HEARTBEAT) {
            return;
        }

        if (message.type() != MessageType.SENSOR_DATA) {
            return;
        }

        Instant receivedAt = clock.instant();

        JsonNode payload = message.payload();

        BigDecimal temperature =
            payload.path("temperature").decimalValue();

        BigDecimal humidity = payload.has("humidity")
            ? payload.path("humidity").decimalValue()
            : null;

        boolean doorOpen =
            payload.path("doorOpen").asBoolean(false);

        boolean saved = readingRepository.save(
            sensorId,
            temperature,
            humidity,
            doorOpen,
            message.ts(),
            receivedAt
        );

        if (saved) {

            publishReading(
                sensorId,
                temperature,
                humidity,
                doorOpen,
                message.ts()
            );
        }
    }

    private void publishReading(
        String sensorId,
        BigDecimal temperature,
        BigDecimal humidity,
        boolean doorOpen,
        Instant measuredAt
    ) {

        Map<String, Object> data = new LinkedHashMap<>();

        data.put("sensorId", sensorId);
        data.put("temperature", temperature);
        data.put("humidity", humidity);
        data.put("doorOpen", doorOpen);
        data.put("measuredAt", measuredAt.toString());

        try {

            publisher.publish("reading.new", data);

        } catch (RuntimeException e) {

            LOGGER.error(
                "Failed to publish reading.new for sensor {}",
                sensorId,
                e
            );
        }
    }
}
