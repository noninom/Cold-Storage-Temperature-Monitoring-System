package com.coldstorage.server.alert;

import com.coldstorage.server.repository.AlertRepository;
import com.coldstorage.server.repository.AlertRepository.NewAlert;
import com.coldstorage.server.repository.AlertRepository.Type;
import com.coldstorage.server.repository.ThresholdRepository;
import com.coldstorage.server.repository.ThresholdRepository.Threshold;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlertEngineTest {

    private static final String SENSOR_1 = "S-001";
    private static final String SENSOR_2 = "S-002";

    private static final Instant START =
        Instant.parse("2026-12-21T08:30:00Z");

    private FakeThresholdRepository thresholds;

    private FakeAlertRepository alerts;

    private List<Event> events;

    private AlertEngine engine;

    private Instant now;

    @BeforeEach
    void setUp() {

        thresholds = new FakeThresholdRepository();

        thresholds.values.put(
            SENSOR_1,
            defaultThreshold(SENSOR_1)
        );

        thresholds.values.put(
            SENSOR_2,
            defaultThreshold(SENSOR_2)
        );

        alerts = new FakeAlertRepository();

        events = new ArrayList<>();

        engine = new AlertEngine(
            thresholds,
            alerts,
            (event, data) -> events.add(
                new Event(event, (Map<?, ?>) data)
            )
        );

        now = START;
    }

    @Test
    void vector10RaisesHighTemperatureAfterTwoReadings()
        throws SQLException {

        reading(SENSOR_1, "-12.5");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());

        Event event = events.get(0);

        assertEquals("alert.raised", event.name());

        assertEquals(
            "HIGH_TEMP",
            event.data().get("type")
        );

        assertEquals(
            "WARNING",
            event.data().get("severity")
        );

        assertEquals(
            "ACTIVE",
            event.data().get("status")
        );

        assertEquals(
            SENSOR_1,
            event.data().get("sensorId")
        );

        assertEquals(
            decimal("-12.5"),
            event.data().get("value")
        );

        assertEquals(
            decimal("-15"),
            event.data().get("threshold")
        );

        assertEquals(
            Set.of(
                "id",
                "sensorId",
                "type",
                "severity",
                "status",
                "message",
                "reason",
                "value",
                "threshold",
                "raisedAt",
                "acknowledgedAt",
                "acknowledgedBy",
                "resolvedAt"
            ),
            event.data().keySet()
        );
    }

    @Test
    void vector11ResolvesHighTemperatureAfterRecovery()
        throws SQLException {

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_1, "-12.5");

        reading(SENSOR_1, "-15.2");

        assertEquals(1, events.size());

        reading(SENSOR_1, "-15.6");

        assertEquals(2, events.size());

        Event event = events.get(1);

        assertEquals(
            "alert.updated",
            event.name()
        );

        assertEquals(
            "RESOLVED",
            event.data().get("status")
        );

        assertEquals(
            events.get(0).data().get("id"),
            event.data().get("id")
        );

        assertTrue(alerts.open.isEmpty());
    }

    @Test
    void resolvesAtExactHighTemperatureRecoveryBoundary()
        throws SQLException {

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_1, "-12.5");

        reading(SENSOR_1, "-15.49");

        assertEquals(1, events.size());

        reading(SENSOR_1, "-15.5");

        assertEquals(2, events.size());

        assertEquals(
            "RESOLVED",
            events.get(1).data().get("status")
        );
    }

    @Test
    void raisesAndResolvesLowTemperature()
        throws SQLException {

        reading(SENSOR_1, "-30");
        reading(SENSOR_1, "-30");

        assertEquals(1, events.size());

        assertEquals(
            "LOW_TEMP",
            events.get(0).data().get("type")
        );

        assertEquals(
            "CRITICAL",
            events.get(0).data().get("severity")
        );

        reading(SENSOR_1, "-24.8");

        assertEquals(1, events.size());

        reading(SENSOR_1, "-24.5");

        assertEquals(2, events.size());

        assertEquals(
            "RESOLVED",
            events.get(1).data().get("status")
        );
    }

    @Test
    void fiveDegreeDifferenceIsCritical()
        throws SQLException {

        reading(SENSOR_1, "-10");
        reading(SENSOR_1, "-10");

        assertEquals(1, events.size());

        assertEquals(
            "CRITICAL",
            events.get(0).data().get("severity")
        );
    }

    @Test
    void doesNotDuplicateOrUpgradeOpenAlert()
        throws SQLException {

        reading(SENSOR_1, "-10.1");
        reading(SENSOR_1, "-10.1");

        assertEquals(
            "WARNING",
            events.get(0).data().get("severity")
        );

        reading(SENSOR_1, "-5");
        reading(SENSOR_1, "-5");

        assertEquals(1, events.size());

        assertEquals(1, alerts.open.size());

        assertEquals(
            "WARNING",
            alerts.open.values()
                .iterator()
                .next()
                .get("severity")
        );
    }

    @Test
    void normalReadingResetsConsecutiveBreachCount()
        throws SQLException {

        reading(SENSOR_1, "-12.5");

        reading(SENSOR_1, "-15");

        reading(SENSOR_1, "-12.5");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());
    }

    @Test
    void keepsBreachCountersSeparateForEachSensor()
        throws SQLException {

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_2, "-12.5");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());

        assertEquals(
            SENSOR_1,
            events.get(0).data().get("sensorId")
        );

        reading(SENSOR_2, "-12.5");

        assertEquals(2, events.size());

        assertEquals(
            SENSOR_2,
            events.get(1).data().get("sensorId")
        );
    }

    @Test
    void ignoresOldAndFutureReadings()
        throws SQLException {

        engine.onReading(
            SENSOR_1,
            decimal("-12.5"),
            now.minusSeconds(61),
            now
        );

        engine.onReading(
            SENSOR_1,
            decimal("-12.5"),
            now.plusSeconds(61),
            now
        );

        reading(SENSOR_1, "-12.5");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());
    }

    @Test
    void acceptsReadingsFromSlightlyAheadSensorClock()
        throws SQLException {

        engine.onReading(
            SENSOR_1,
            decimal("-12.5"),
            now.plusSeconds(5),
            now
        );

        engine.onReading(
            SENSOR_1,
            decimal("-12.5"),
            now.plusSeconds(5),
            now
        );

        assertEquals(1, events.size());
    }

    @Test
    void acceptsReadingExactlySixtySecondsOld()
        throws SQLException {

        engine.onReading(
            SENSOR_1,
            decimal("-12.5"),
            now.minusSeconds(60),
            now
        );

        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());
    }

    @Test
    void reloadsThresholdAndResetsCountersWhenChanged()
        throws SQLException {

        reading(SENSOR_1, "-12.5");

        assertEquals(1, thresholds.readCount);

        thresholds.values.put(
            SENSOR_1,
            new Threshold(
                SENSOR_1,
                decimal("-25"),
                decimal("-10"),
                2,
                decimal("0.5")
            )
        );

        engine.onThresholdChanged(SENSOR_1);

        assertEquals(2, thresholds.readCount);

        reading(SENSOR_1, "-12.5");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-8");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-8");

        assertEquals(1, events.size());

        assertEquals(
            decimal("-10"),
            events.get(0).data().get("threshold")
        );

        assertEquals(2, thresholds.readCount);
    }

    @Test
    void raisesOfflineAlertAndResolvesAfterReconnect()
        throws SQLException {

        reading(SENSOR_1, "-12.5");

        engine.onSensorOffline(SENSOR_1, now);

        engine.onSensorOffline(SENSOR_1, now);

        assertEquals(1, events.size());

        assertEquals(
            "SENSOR_OFFLINE",
            events.get(0).data().get("type")
        );

        assertEquals(
            "CRITICAL",
            events.get(0).data().get("severity")
        );

        engine.onSensorOnline(
            SENSOR_1,
            now.plusSeconds(40)
        );

        assertEquals(2, events.size());

        assertEquals(
            "alert.updated",
            events.get(1).name()
        );

        assertEquals(
            "RESOLVED",
            events.get(1).data().get("status")
        );

        now = now.plusSeconds(40);

        reading(SENSOR_1, "-12.5");

        assertEquals(2, events.size());

        reading(SENSOR_1, "-12.5");

        assertEquals(3, events.size());

        assertEquals(
            "HIGH_TEMP",
            events.get(2).data().get("type")
        );
    }

    @Test
    void resetsBreachCounterWhenSessionDisconnects()
        throws SQLException {

        reading(SENSOR_1, "-12.5");

        engine.resetSensor(SENSOR_1);

        reading(SENSOR_1, "-12.5");

        assertTrue(events.isEmpty());

        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());
    }

    @Test
    void canRaiseNewAlertAfterPreviousAlertResolved()
        throws SQLException {

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_1, "-12.5");

        reading(SENSOR_1, "-15.6");

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_1, "-12.5");

        assertEquals(3, events.size());

        assertEquals(
            "alert.raised",
            events.get(2).name()
        );

        assertEquals(
            2L,
            events.get(2).data().get("id")
        );
    }

    @Test
    void existingOpenAlertDoesNotPublishAgainAfterStateReset()
        throws SQLException {

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_1, "-12.5");

        engine.resetSensor(SENSOR_1);

        reading(SENSOR_1, "-12.5");
        reading(SENSOR_1, "-12.5");

        assertEquals(1, events.size());

        assertEquals(1, alerts.open.size());
    }

    private void reading(
        String sensorId,
        String temperature
    ) throws SQLException {

        now = now.plusSeconds(2);

        engine.onReading(
            sensorId,
            decimal(temperature),
            now,
            now
        );
    }

    private static BigDecimal decimal(String value) {

        return new BigDecimal(value);
    }

    private static Threshold defaultThreshold(
        String sensorId
    ) {

        return new Threshold(
            sensorId,
            decimal("-25"),
            decimal("-15"),
            2,
            decimal("0.5")
        );
    }

    private record Event(
        String name,
        Map<?, ?> data
    ) {
    }

    private record AlertKey(
        String sensorId,
        Type type
    ) {
    }

    private static final class FakeThresholdRepository
        implements ThresholdRepository {

        private final Map<String, Threshold> values =
            new HashMap<>();

        private int readCount;

        @Override
        public Optional<Threshold> findBySensorId(
            String sensorId
        ) {

            readCount++;

            return Optional.ofNullable(
                values.get(sensorId)
            );
        }
    }

    private static final class FakeAlertRepository
        implements AlertRepository {

        private final Map<AlertKey, Map<String, Object>> open =
            new HashMap<>();

        private long nextId = 1;

        @Override
        public Optional<Map<String, Object>> raise(
            NewAlert alert
        ) {

            AlertKey key = new AlertKey(
                alert.sensorId(),
                alert.type()
            );

            if (open.containsKey(key)) {
                return Optional.empty();
            }

            Map<String, Object> data =
                new LinkedHashMap<>();

            data.put("id", nextId++);
            data.put("sensorId", alert.sensorId());
            data.put("type", alert.type().name());
            data.put("severity", alert.severity().name());
            data.put("status", "ACTIVE");
            data.put("message", alert.message());
            data.put("reason", null);
            data.put("value", alert.value());
            data.put("threshold", alert.threshold());

            data.put(
                "raisedAt",
                alert.raisedAt().toString()
            );

            data.put("acknowledgedAt", null);
            data.put("acknowledgedBy", null);
            data.put("resolvedAt", null);

            open.put(key, data);

            return Optional.of(
                new LinkedHashMap<>(data)
            );
        }

        @Override
        public Optional<Map<String, Object>> resolveOpen(
            String sensorId,
            Type type,
            Instant resolvedAt
        ) {

            AlertKey key = new AlertKey(
                sensorId,
                type
            );

            Map<String, Object> data =
                open.remove(key);

            if (data == null) {
                return Optional.empty();
            }

            data.put("status", "RESOLVED");

            data.put(
                "resolvedAt",
                resolvedAt.toString()
            );

            return Optional.of(
                new LinkedHashMap<>(data)
            );
        }
    }
}
