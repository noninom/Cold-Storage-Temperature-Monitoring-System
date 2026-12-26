package com.coldstorage.server.tcp;

import com.coldstorage.server.protocol.MessageType;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.repository.ReadingRepository;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;

public final class ReadingMessageHandler
    implements ValidatedMessageHandler {

    private final ReadingRepository readingRepository;
    private final Clock clock;

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock
    ) {
        this.readingRepository = readingRepository;
        this.clock = clock;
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

        readingRepository.save(
            sensorId,
            temperature,
            humidity,
            doorOpen,
            message.ts(),
            receivedAt
        );
    }
}
