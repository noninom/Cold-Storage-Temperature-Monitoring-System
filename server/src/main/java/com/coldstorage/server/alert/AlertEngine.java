package com.coldstorage.server.alert;

import com.coldstorage.server.realtime.RealtimePublisher;
import com.coldstorage.server.repository.AlertRepository;
import com.coldstorage.server.repository.AlertRepository.NewAlert;
import com.coldstorage.server.repository.AlertRepository.Severity;
import com.coldstorage.server.repository.AlertRepository.Type;
import com.coldstorage.server.repository.ThresholdRepository;
import com.coldstorage.server.repository.ThresholdRepository.Threshold;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class AlertEngine
    implements AlertService, ThresholdChangeListener {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(AlertEngine.class);

    private static final int LOCK_COUNT = 64;

    private static final long MAX_READING_AGE_SECONDS = 60;

    /** Sensor chạy trên máy khác có thể lệch đồng hồ nhẹ; số đo "tương lai" trong ngưỡng này vẫn được đánh giá. */
    private static final long MAX_CLOCK_SKEW_SECONDS = 60;

    private static final BigDecimal CRITICAL_DIFFERENCE =
        new BigDecimal("5");

    private final ThresholdRepository thresholdRepository;

    private final AlertRepository alertRepository;

    private final RealtimePublisher publisher;

    private final Map<String, SensorState> states =
        new ConcurrentHashMap<>();

    private final Object[] locks =
        new Object[LOCK_COUNT];

    public AlertEngine(
        ThresholdRepository thresholdRepository,
        AlertRepository alertRepository,
        RealtimePublisher publisher
    ) {

        this.thresholdRepository =
            Objects.requireNonNull(thresholdRepository);

        this.alertRepository =
            Objects.requireNonNull(alertRepository);

        this.publisher =
            Objects.requireNonNull(publisher);

        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
    }

    public void onReading(
        String sensorId,
        BigDecimal temperature,
        Instant measuredAt,
        Instant receivedAt
    ) throws SQLException {

        Objects.requireNonNull(sensorId);
        Objects.requireNonNull(temperature);
        Objects.requireNonNull(measuredAt);
        Objects.requireNonNull(receivedAt);

        // Only evaluate readings within the last 60 seconds.
        if (
            measuredAt.isBefore(
                receivedAt.minusSeconds(
                    MAX_READING_AGE_SECONDS
                )
            )
                || measuredAt.isAfter(
                    receivedAt.plusSeconds(
                        MAX_CLOCK_SKEW_SECONDS
                    )
                )
        ) {
            return;
        }

        synchronized (lockFor(sensorId)) {

            SensorState state = loadState(sensorId);

            if (state.threshold.isEmpty()) {
                return;
            }

            Threshold threshold =
                state.threshold.get();

            evaluateHighTemperature(
                sensorId,
                temperature,
                receivedAt,
                threshold,
                state
            );

            evaluateLowTemperature(
                sensorId,
                temperature,
                receivedAt,
                threshold,
                state
            );
        }
    }

    private void evaluateHighTemperature(
        String sensorId,
        BigDecimal temperature,
        Instant occurredAt,
        Threshold threshold,
        SensorState state
    ) throws SQLException {

        BigDecimal recoveryLimit =
            threshold.maxTemp().subtract(
                threshold.hysteresis()
            );

        if (temperature.compareTo(recoveryLimit) <= 0) {

            resolve(
                sensorId,
                Type.HIGH_TEMP,
                occurredAt
            );
        }

        if (
            temperature.compareTo(
                threshold.maxTemp()
            ) <= 0
        ) {

            state.highCount = 0;
            state.highHandled = false;

            return;
        }

        state.highCount = Math.min(
            state.highCount + 1,
            threshold.breachCount()
        );

        if (
            state.highCount >= threshold.breachCount()
                && !state.highHandled
        ) {

            BigDecimal difference =
                temperature.subtract(
                    threshold.maxTemp()
                );

            raise(
                new NewAlert(
                    sensorId,
                    Type.HIGH_TEMP,
                    severityOf(difference),
                    sensorId + ": "
                        + temperature.toPlainString()
                        + "°C vượt ngưỡng tối đa "
                        + threshold.maxTemp().toPlainString()
                        + "°C",
                    temperature,
                    threshold.maxTemp(),
                    occurredAt
                )
            );

            state.highHandled = true;
        }
    }

    private void evaluateLowTemperature(
        String sensorId,
        BigDecimal temperature,
        Instant occurredAt,
        Threshold threshold,
        SensorState state
    ) throws SQLException {

        BigDecimal recoveryLimit =
            threshold.minTemp().add(
                threshold.hysteresis()
            );

        if (temperature.compareTo(recoveryLimit) >= 0) {

            resolve(
                sensorId,
                Type.LOW_TEMP,
                occurredAt
            );
        }

        if (
            temperature.compareTo(
                threshold.minTemp()
            ) >= 0
        ) {

            state.lowCount = 0;
            state.lowHandled = false;

            return;
        }

        state.lowCount = Math.min(
            state.lowCount + 1,
            threshold.breachCount()
        );

        if (
            state.lowCount >= threshold.breachCount()
                && !state.lowHandled
        ) {

            BigDecimal difference =
                threshold.minTemp().subtract(
                    temperature
                );

            raise(
                new NewAlert(
                    sensorId,
                    Type.LOW_TEMP,
                    severityOf(difference),
                    sensorId + ": "
                        + temperature.toPlainString()
                        + "°C thấp hơn ngưỡng tối thiểu "
                        + threshold.minTemp().toPlainString()
                        + "°C",
                    temperature,
                    threshold.minTemp(),
                    occurredAt
                )
            );

            state.lowHandled = true;
        }
    }

    @Override
    public void onSensorOnline(
        String sensorId,
        Instant occurredAt
    ) throws SQLException {

        synchronized (lockFor(sensorId)) {

            resolve(
                sensorId,
                Type.SENSOR_OFFLINE,
                occurredAt
            );
        }
    }

    @Override
    public void onSensorOffline(
        String sensorId,
        Instant occurredAt
    ) throws SQLException {

        synchronized (lockFor(sensorId)) {

            states.remove(sensorId);

            raise(
                new NewAlert(
                    sensorId,
                    Type.SENSOR_OFFLINE,
                    Severity.CRITICAL,
                    sensorId + ": Phiên sensor hết hạn",
                    null,
                    null,
                    occurredAt
                )
            );
        }
    }

    public void resetSensor(String sensorId) {

        synchronized (lockFor(sensorId)) {

            states.remove(sensorId);
        }
    }

    @Override
    public void onThresholdChanged(String sensorId) {

        synchronized (lockFor(sensorId)) {

            // Remove the old threshold and violation counters.
            states.remove(sensorId);

            try {

                loadState(sensorId);

                LOGGER.info(
                    "Threshold cache refreshed for sensor {}",
                    sensorId
                );

            } catch (SQLException e) {

                LOGGER.error(
                    "Failed to refresh threshold for sensor {}",
                    sensorId,
                    e
                );

                // The next reading will retry loading the threshold.
            }
        }
    }

    private SensorState loadState(
        String sensorId
    ) throws SQLException {

        SensorState state = states.get(sensorId);

        if (state != null) {
            return state;
        }

        Optional<Threshold> threshold =
            thresholdRepository.findBySensorId(sensorId);

        SensorState newState =
            new SensorState(threshold);

        states.put(sensorId, newState);

        return newState;
    }

    private Severity severityOf(
        BigDecimal difference
    ) {

        return difference.compareTo(
            CRITICAL_DIFFERENCE
        ) >= 0
            ? Severity.CRITICAL
            : Severity.WARNING;
    }

    private void raise(
        NewAlert alert
    ) throws SQLException {

        Optional<Map<String, Object>> result =
            alertRepository.raise(alert);

        if (result.isEmpty()) {
            return;
        }

        Map<String, Object> data = result.get();

        LOGGER.info(
            "Alert raised: id={}, sensor={}, type={}, severity={}",
            data.get("id"),
            alert.sensorId(),
            alert.type(),
            alert.severity()
        );

        publish("alert.raised", data);
    }

    private void resolve(
        String sensorId,
        Type type,
        Instant occurredAt
    ) throws SQLException {

        Optional<Map<String, Object>> result =
            alertRepository.resolveOpen(
                sensorId,
                type,
                occurredAt
            );

        if (result.isEmpty()) {
            return;
        }

        Map<String, Object> data = result.get();

        LOGGER.info(
            "Alert resolved: id={}, sensor={}, type={}",
            data.get("id"),
            sensorId,
            type
        );

        publish("alert.updated", data);
    }

    private void publish(
        String event,
        Map<String, Object> data
    ) {

        try {

            publisher.publish(event, data);

        } catch (RuntimeException e) {

            LOGGER.error(
                "Failed to publish event {} for alert {}",
                event,
                data.get("id"),
                e
            );
        }
    }

    private Object lockFor(String sensorId) {

        int index = Math.floorMod(
            sensorId.hashCode(),
            locks.length
        );

        return locks[index];
    }

    private static final class SensorState {

        private final Optional<Threshold> threshold;

        private int highCount;

        private int lowCount;

        private boolean highHandled;

        private boolean lowHandled;

        private SensorState(
            Optional<Threshold> threshold
        ) {

            this.threshold = threshold;
        }
    }
}
