package com.coldstorage.server.tcp;

import com.coldstorage.server.alert.AlertEngine;
import com.coldstorage.server.api.ApiRepository;
import com.coldstorage.server.repository.AlertRepository.NewAlert;
import com.coldstorage.server.repository.AlertRepository.Severity;
import com.coldstorage.server.repository.AlertRepository.Type;
import com.coldstorage.server.repository.JdbcAlertRepository;
import com.coldstorage.server.repository.JdbcReadingRepository;
import com.coldstorage.server.repository.JdbcSensorRepository;
import com.coldstorage.server.repository.JdbcThresholdRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class AlertEngineIntegrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:16");

    private static final String SENSOR_ID = "S-001";

    private static final Instant NOW =
        Instant.parse("2026-12-23T08:00:00Z");

    private static final Clock CLOCK =
        Clock.fixed(NOW, ZoneOffset.UTC);

    private static final ObjectMapper MAPPER =
        new ObjectMapper();

    private static HikariDataSource dataSource;

    private JdbcSensorRepository sensors;

    private JdbcAlertRepository alerts;

    private ApiRepository apiRepository;

    private AlertEngine engine;

    private SessionRegistry registry;

    private ReadingMessageHandler handler;

    private List<Event> events;

    @BeforeAll
    static void startDatabase() {

        HikariConfig config = new HikariConfig();

        config.setJdbcUrl(POSTGRES.getJdbcUrl());
        config.setUsername(POSTGRES.getUsername());
        config.setPassword(POSTGRES.getPassword());

        dataSource = new HikariDataSource(config);

        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate();
    }

    @AfterAll
    static void stopDatabase() {

        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void setUp() throws SQLException {

        try (
            Connection connection =
                dataSource.getConnection();

            Statement statement =
                connection.createStatement()
        ) {

            statement.executeUpdate(
                "DELETE FROM alerts"
            );

            statement.executeUpdate(
                "DELETE FROM readings"
            );

            statement.executeUpdate(
                """
                DELETE FROM users
                WHERE username = 't3-test-admin'
                """
            );

            statement.executeUpdate(
                """
                UPDATE sensors
                SET status = 'OFFLINE',
                    last_seen_at = NULL
                """
            );

            statement.executeUpdate(
                """
                UPDATE thresholds
                SET min_temp = -25,
                    max_temp = -15,
                    breach_count = 2,
                    hysteresis = 0.5,
                    updated_by = NULL
                WHERE sensor_id = 'S-001'
                """
            );
        }

        sensors = new JdbcSensorRepository(dataSource);

        alerts = new JdbcAlertRepository(dataSource);

        apiRepository = new ApiRepository(dataSource);

        events = new CopyOnWriteArrayList<>();

        engine = new AlertEngine(
            new JdbcThresholdRepository(dataSource),
            alerts,
            this::recordEvent
        );

        registry = new SessionRegistry(
            sensors,
            engine,
            this::recordEvent
        );

        handler = new ReadingMessageHandler(
            new JdbcReadingRepository(dataSource),
            CLOCK,
            engine
        );
    }

    @Test
    void vectors10And11RaiseAndResolveHighTemperature()
        throws Exception {

        withConnection((output, reader) -> {

            authenticate(output, reader);

            sendReading(
                output, reader,
                "2", NOW.minusSeconds(10), "-12.5"
            );

            assertTrue(allAlerts().isEmpty());
            assertTrue(alertEvents().isEmpty());

            sendReading(
                output, reader,
                "3", NOW.minusSeconds(8), "-12.5"
            );

            Map<?, ?> raised = onlyAlert();

            assertEquals(
                "HIGH_TEMP",
                raised.get("type")
            );

            assertEquals(
                "WARNING",
                raised.get("severity")
            );

            assertEquals(
                "ACTIVE",
                raised.get("status")
            );

            assertEquals(
                decimal("-12.50"),
                raised.get("value")
            );

            assertEquals(
                decimal("-15.00"),
                raised.get("threshold")
            );

            assertNull(raised.get("reason"));
            assertNull(raised.get("resolvedAt"));

            assertEquals(1, alertEvents().size());

            assertEquals(
                "alert.raised",
                alertEvents().get(0).name()
            );

            assertEquals(
                raised,
                alertEvents().get(0).data()
            );

            assertFullPayload(raised);

            sendReading(
                output, reader,
                "4", NOW.minusSeconds(6), "-15.2"
            );

            assertEquals(
                "ACTIVE",
                onlyAlert().get("status")
            );

            assertEquals(1, alertEvents().size());

            sendReading(
                output, reader,
                "5", NOW.minusSeconds(4), "-15.6"
            );

            Map<?, ?> resolved = onlyAlert();

            assertEquals(
                "RESOLVED",
                resolved.get("status")
            );

            assertEquals(
                raised.get("id"),
                resolved.get("id")
            );

            assertNotNull(
                resolved.get("resolvedAt")
            );

            assertEquals(2, alertEvents().size());

            assertEquals(
                "alert.updated",
                alertEvents().get(1).name()
            );

            assertEquals(
                resolved,
                alertEvents().get(1).data()
            );

            assertEquals(4, readingCount());
        });
    }

    @Test
    void duplicateReadingDoesNotIncreaseBreachCount()
        throws Exception {

        withConnection((output, reader) -> {

            authenticate(output, reader);

            Instant measuredAt =
                NOW.minusSeconds(10);

            sendReading(
                output, reader,
                "2", measuredAt, "-12.5"
            );

            sendReading(
                output, reader,
                "3", measuredAt, "-12.5"
            );

            assertEquals(1, readingCount());

            assertTrue(allAlerts().isEmpty());

            assertTrue(alertEvents().isEmpty());

            sendReading(
                output, reader,
                "4", NOW.minusSeconds(8), "-12.5"
            );

            assertEquals(2, readingCount());

            assertEquals(
                "HIGH_TEMP",
                onlyAlert().get("type")
            );

            assertEquals(1, alertEvents().size());
        });
    }

    @Test
    void ignoresUniqueViolationForExistingOpenAlert()
        throws Exception {

        NewAlert alert = new NewAlert(
            SENSOR_ID,
            Type.HIGH_TEMP,
            Severity.WARNING,
            "High temperature test",
            decimal("-12.5"),
            decimal("-15"),
            NOW
        );

        assertTrue(alerts.raise(alert).isPresent());

        SQLException duplicate = assertThrows(
            SQLException.class,
            () -> {

                try (
                    Connection connection =
                        dataSource.getConnection();

                    Statement statement =
                        connection.createStatement()
                ) {

                    statement.executeUpdate(
                        """
                        INSERT INTO alerts (
                            sensor_id,
                            type,
                            severity,
                            status,
                            message
                        )
                        VALUES (
                            'S-001',
                            'HIGH_TEMP',
                            'WARNING',
                            'ACTIVE',
                            'Duplicate test'
                        )
                        """
                    );
                }
            }
        );

        assertEquals(
            "23505",
            duplicate.getSQLState()
        );

        assertTrue(alerts.raise(alert).isEmpty());

        assertEquals(1, allAlerts().size());

        NewAlert unknownSensor = new NewAlert(
            "S-999",
            Type.HIGH_TEMP,
            Severity.WARNING,
            "Foreign key test",
            decimal("-12.5"),
            decimal("-15"),
            NOW
        );

        SQLException foreignKeyError = assertThrows(
            SQLException.class,
            () -> alerts.raise(unknownSensor)
        );

        assertEquals(
            "23503",
            foreignKeyError.getSQLState()
        );
    }

    @Test
    void resolvesAcknowledgedAlertAndPreservesAuditFields()
        throws Exception {

        NewAlert alert = new NewAlert(
            SENSOR_ID,
            Type.HIGH_TEMP,
            Severity.WARNING,
            "Acknowledged alert test",
            decimal("-12.5"),
            decimal("-15"),
            NOW
        );

        Map<String, Object> created =
            alerts.raise(alert).orElseThrow();

        long alertId =
            ((Number) created.get("id")).longValue();

        long adminId = createTestAdmin();

        Map<String, Object> acknowledged =
            apiRepository.acknowledge(
                alertId,
                adminId
            );

        assertEquals(
            "ACKNOWLEDGED",
            acknowledged.get("status")
        );

        assertEquals(
            "t3-test-admin",
            acknowledged.get("acknowledgedBy")
        );

        assertNotNull(
            acknowledged.get("acknowledgedAt")
        );

        Instant recoveredAt =
            Instant.now().plusSeconds(1);

        engine.onReading(
            SENSOR_ID,
            decimal("-15.6"),
            recoveredAt,
            recoveredAt
        );

        Map<?, ?> resolved = onlyAlert();

        assertEquals(
            "RESOLVED",
            resolved.get("status")
        );

        assertEquals(
            acknowledged.get("acknowledgedAt"),
            resolved.get("acknowledgedAt")
        );

        assertEquals(
            acknowledged.get("acknowledgedBy"),
            resolved.get("acknowledgedBy")
        );

        assertNotNull(
            resolved.get("resolvedAt")
        );

        assertEquals(1, alertEvents().size());

        assertEquals(
            "alert.updated",
            alertEvents().get(0).name()
        );

        assertEquals(
            resolved,
            alertEvents().get(0).data()
        );
    }

    @Test
    void refreshesThresholdCacheAfterDatabaseUpdate()
        throws Exception {

        engine.onReading(
            SENSOR_ID,
            decimal("-12.5"),
            NOW.minusSeconds(10),
            NOW
        );

        assertTrue(allAlerts().isEmpty());

        long adminId = createTestAdmin();

        apiRepository.updateThreshold(
            SENSOR_ID,
            decimal("-25"),
            decimal("-10"),
            2,
            decimal("0.5"),
            adminId
        );

        engine.onThresholdChanged(SENSOR_ID);

        engine.onReading(
            SENSOR_ID,
            decimal("-12.5"),
            NOW.minusSeconds(8),
            NOW
        );

        assertTrue(allAlerts().isEmpty());

        engine.onReading(
            SENSOR_ID,
            decimal("-8"),
            NOW.minusSeconds(6),
            NOW
        );

        assertTrue(allAlerts().isEmpty());

        engine.onReading(
            SENSOR_ID,
            decimal("-8"),
            NOW.minusSeconds(4),
            NOW
        );

        Map<?, ?> alert = onlyAlert();

        assertEquals(
            "HIGH_TEMP",
            alert.get("type")
        );

        assertEquals(
            decimal("-10.00"),
            alert.get("threshold")
        );

        assertEquals(
            decimal("-8.00"),
            alert.get("value")
        );

        assertEquals(1, alertEvents().size());
    }

    @Test
    void vector12RaisesOfflineAlertAndResolvesOnReconnect()
        throws Exception {

        assertEquals("OFFLINE", sensorStatus());

        try (
            HeartbeatIntegrationTest.Peer peer =
                new HeartbeatIntegrationTest.Peer(
                    sensors,
                    registry,
                    CLOCK,
                    handler,
                    5000,
                    3000,
                    5000
                )
        ) {

            peer.authenticate();

            assertEquals("ONLINE", sensorStatus());

            assertTrue(allAlerts().isEmpty());

            HeartbeatIntegrationTest.assertTimeout(peer);

            peer.awaitClosed();

            assertEquals("OFFLINE", sensorStatus());

            Map<?, ?> offline = onlyAlert();

            assertEquals(
                "SENSOR_OFFLINE",
                offline.get("type")
            );

            assertEquals(
                "CRITICAL",
                offline.get("severity")
            );

            assertEquals(
                "ACTIVE",
                offline.get("status")
            );

            assertNull(offline.get("value"));

            assertNull(offline.get("threshold"));

            assertEquals(1, alertEvents().size());

            assertEquals(
                "alert.raised",
                alertEvents().get(0).name()
            );

            assertEquals(
                offline,
                alertEvents().get(0).data()
            );
        }

        Clock reconnectClock = Clock.fixed(
            NOW.plusSeconds(40),
            ZoneOffset.UTC
        );

        try (
            HeartbeatIntegrationTest.Peer peer =
                new HeartbeatIntegrationTest.Peer(
                    sensors,
                    registry,
                    reconnectClock,
                    handler,
                    5000,
                    3000,
                    5000
                )
        ) {

            peer.authenticate();

            assertEquals("ONLINE", sensorStatus());

            Map<?, ?> resolved = onlyAlert();

            assertEquals(
                "RESOLVED",
                resolved.get("status")
            );

            assertEquals(2, alertEvents().size());

            assertEquals(
                "alert.updated",
                alertEvents().get(1).name()
            );

            assertEquals(
                resolved,
                alertEvents().get(1).data()
            );

            assertEquals(
                alertEvents().get(0).data().get("id"),
                alertEvents().get(1).data().get("id")
            );
        }
    }

    @Test
    void resetsBreachCountAfterNormalDisconnect()
        throws Exception {

        withConnection((output, reader) -> {

            authenticate(output, reader);

            sendReading(
                output, reader,
                "2", NOW.minusSeconds(10), "-12.5"
            );

            assertTrue(allAlerts().isEmpty());
        });

        assertEquals("OFFLINE", sensorStatus());

        withConnection((output, reader) -> {

            authenticate(output, reader);

            sendReading(
                output, reader,
                "2", NOW.minusSeconds(8), "-12.5"
            );

            assertTrue(allAlerts().isEmpty());

            sendReading(
                output, reader,
                "3", NOW.minusSeconds(6), "-12.5"
            );

            assertEquals(
                "HIGH_TEMP",
                onlyAlert().get("type")
            );
        });
    }

    private long createTestAdmin()
        throws SQLException {

        String sql = """
            INSERT INTO users (
                username,
                password_hash,
                role
            )
            VALUES (?, ?, 'ADMIN')
            RETURNING id
            """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(
                1, "t3-test-admin"
            );

            statement.setString(
                2, "unused-test-password-hash"
            );

            try (
                ResultSet result = statement.executeQuery()
            ) {

                assertTrue(result.next());

                return result.getLong("id");
            }
        }
    }

    private List<?> allAlerts()
        throws SQLException {

        Map<String, Object> result =
            apiRepository.listAlerts(
                new ApiRepository.AlertFilter(
                    null,
                    null,
                    SENSOR_ID,
                    null,
                    null
                ),
                1,
                50
            );

        return (List<?>) result.get("items");
    }

    private Map<?, ?> onlyAlert()
        throws SQLException {

        List<?> result = allAlerts();

        assertEquals(1, result.size());

        return (Map<?, ?>) result.get(0);
    }

    private long readingCount()
        throws SQLException {

        String sql = """
            SELECT count(*)
            FROM readings
            WHERE sensor_id = ?
            """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, SENSOR_ID);

            try (
                ResultSet result = statement.executeQuery()
            ) {

                assertTrue(result.next());

                return result.getLong(1);
            }
        }
    }

    private String sensorStatus()
        throws SQLException {

        Map<String, Object> sensor =
            apiRepository.findSensor(SENSOR_ID)
                .orElseThrow();

        return (String) sensor.get("status");
    }

    private void recordEvent(
        String event,
        Object data
    ) {

        events.add(
            new Event(
                event,
                (Map<?, ?>) data
            )
        );
    }

    private List<Event> alertEvents() {

        return events.stream()
            .filter(event ->
                event.name().startsWith("alert.")
            )
            .toList();
    }

    private void assertFullPayload(
        Map<?, ?> data
    ) {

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
            data.keySet()
        );

        JsonNode json = MAPPER.valueToTree(data);

        assertTrue(
            json.path("id").isIntegralNumber()
        );

        assertTrue(
            json.path("value").isNumber()
        );

        assertTrue(
            json.path("threshold").isNumber()
        );

        assertTrue(
            json.path("reason").isNull()
        );

        assertTrue(
            json.path("raisedAt")
                .asText()
                .endsWith("Z")
        );
    }

    private void authenticate(
        OutputStream output,
        BufferedReader reader
    ) throws Exception {

        send(
            output,
            "AUTH",
            "1",
            NOW,
            """
            {
                "sensorId": "S-001",
                "token": "demo-token-s001"
            }
            """
        );

        assertEquals(
            "AUTH_ACK",
            read(reader).path("type").asText()
        );
    }

    private void sendReading(
        OutputStream output,
        BufferedReader reader,
        String id,
        Instant measuredAt,
        String temperature
    ) throws Exception {

        send(
            output,
            "SENSOR_DATA",
            id,
            measuredAt,
            """
            {
                "temperature": %s
            }
            """.formatted(temperature)
        );

        JsonNode response = read(reader);

        assertEquals(
            "ACK",
            response.path("type").asText()
        );

        assertEquals(
            id,
            response.path("payload")
                .path("refId").asText()
        );
    }

    private void send(
        OutputStream output,
        String type,
        String id,
        Instant timestamp,
        String payload
    ) throws Exception {

        String message = """
            {"v":1,"type":"%s","id":"%s","ts":"%s","payload":%s}
            """.formatted(
            type,
            id,
            timestamp,
            MAPPER.readTree(payload)
        );

        output.write(
            message.getBytes(StandardCharsets.UTF_8)
        );

        output.flush();
    }

    private JsonNode read(
        BufferedReader reader
    ) throws Exception {

        String line = reader.readLine();

        assertNotNull(line);

        return MAPPER.readTree(line);
    }

    private void withConnection(
        ConnectionTest test
    ) throws Exception {

        ExecutorService executor =
            Executors.newSingleThreadExecutor();

        InetAddress loopback =
            InetAddress.getLoopbackAddress();

        try (
            ServerSocket listener =
                new ServerSocket(0, 1, loopback);

            Socket client =
                new Socket(
                    loopback,
                    listener.getLocalPort()
                );

            Socket accepted = listener.accept();

            BufferedReader reader =
                new BufferedReader(
                    new InputStreamReader(
                        client.getInputStream(),
                        StandardCharsets.UTF_8
                    )
                );

            OutputStream output =
                client.getOutputStream()
        ) {

            client.setSoTimeout(5000);

            Future<?> task = executor.submit(
                new ClientHandler(
                    accepted,
                    sensors,
                    handler,
                    CLOCK,
                    registry
                )
            );

            try {

                test.run(output, reader);

            } finally {

                client.close();

                task.get(5, TimeUnit.SECONDS);
            }

        } finally {

            executor.shutdownNow();

            executor.awaitTermination(
                5,
                TimeUnit.SECONDS
            );
        }
    }

    private static BigDecimal decimal(
        String value
    ) {

        return new BigDecimal(value);
    }

    private record Event(
        String name,
        Map<?, ?> data
    ) {
    }

    @FunctionalInterface
    private interface ConnectionTest {

        void run(
            OutputStream output,
            BufferedReader reader
        ) throws Exception;
    }
}
