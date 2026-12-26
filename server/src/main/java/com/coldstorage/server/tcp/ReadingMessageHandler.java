package com.coldstorage.server.tcp;

import com.coldstorage.server.alert.AlertService;
import com.coldstorage.server.protocol.MessageType;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.realtime.NoOpRealtimePublisher;
import com.coldstorage.server.realtime.RealtimePublisher;
import com.coldstorage.server.repository.ReadingRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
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

    private final RealtimePublisher publisher;

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock
    ) {

        this(
            readingRepository,
            clock,
            AlertService.noop(),
            new NoOpRealtimePublisher()
        );
    }

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock,
        AlertService alertService
    ) {

        this(
            readingRepository,
            clock,
            alertService,
            new NoOpRealtimePublisher()
        );
    }

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock,
        RealtimePublisher publisher
    ) {

        this(
            readingRepository,
            clock,
            AlertService.noop(),
            publisher
        );
    }

    public ReadingMessageHandler(
        ReadingRepository readingRepository,
        Clock clock,
        AlertService alertService,
        RealtimePublisher publisher
    ) {

        this.readingRepository =
            Objects.requireNonNull(readingRepository);

        this.clock =
            Objects.requireNonNull(clock);

        this.alertService =
            Objects.requireNonNull(alertService);

        this.publisher =
            Objects.requireNonNull(publisher);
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

        if (!saved) {

            LOGGER.debug(
                "Skipping duplicate reading: sensor={}, measuredAt={}",
                sensorId,
                message.ts()
            );

            return;
        }

        publishReading(
            sensorId,
            temperature,
            humidity,
            doorOpen,
            message.ts()
        );

        try {

            alertService.onReading(
                sensorId,
                temperature,
                message.ts(),
                receivedAt
            );

        } catch (SQLException | RuntimeException e) {

            // Reading đã lưu; lỗi của Alert Engine không được làm hỏng phiên sensor.
            LOGGER.error(
                "Failed to evaluate alerts for persisted reading: sensor={}, measuredAt={}",
                sensorId,
                message.ts(),
                e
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

        Map<String, Object> data =
            new LinkedHashMap<>();

        data.put("sensorId", sensorId);
        data.put("temperature", temperature);
        data.put("humidity", humidity);
        data.put("doorOpen", doorOpen);

        data.put(
            "measuredAt",
            measuredAt.toString()
        );

        try {

            publisher.publish(
                "reading.new",
                data
            );

        } catch (RuntimeException e) {

            LOGGER.error(
                "Failed to publish reading.new for sensor {}",
                sensorId,
                e
            );
        }
    }
}
