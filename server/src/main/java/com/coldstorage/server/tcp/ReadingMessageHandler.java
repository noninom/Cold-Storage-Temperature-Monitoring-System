package com.coldstorage.server.tcp;

import com.coldstorage.server.alert.AlertService;
import com.coldstorage.server.protocol.MessageType;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.repository.ReadingRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

public final class ReadingMessageHandler
    implements ValidatedMessageHandler {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(
            ReadingMessageHandler.class
        );

    private final ReadingRepository readingRepository;

    private final Clock clock;

    private final AlertService alertService;

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock
    ) {

        this(
            readingRepository,
            clock,
            AlertService.noop()
        );
    }

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock,
        AlertService alertService
    ) {

        this.readingRepository =
            Objects.requireNonNull(readingRepository);

        this.clock =
            Objects.requireNonNull(clock);

        this.alertService =
            Objects.requireNonNull(alertService);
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

        boolean inserted = readingRepository.save(
            sensorId,
            temperature,
            humidity,
            doorOpen,
            message.ts(),
            receivedAt
        );

        if (!inserted) {

            LOGGER.debug(
                "Skipping alert evaluation for duplicate reading: sensor={}, measuredAt={}",
                sensorId,
                message.ts()
            );

            return;
        }

        try {

            alertService.onReading(
                sensorId,
                temperature,
                message.ts(),
                receivedAt
            );

        } catch (SQLException e) {

            LOGGER.error(
                "Failed to evaluate alerts for persisted reading: sensor={}, measuredAt={}",
                sensorId,
                message.ts(),
                e
            );
        }
    }
}
