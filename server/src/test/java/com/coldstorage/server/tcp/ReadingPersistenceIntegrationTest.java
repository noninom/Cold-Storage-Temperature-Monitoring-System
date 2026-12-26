package com.coldstorage.server.tcp;

import com.coldstorage.server.repository.JdbcReadingRepository;
import com.coldstorage.server.repository.JdbcSensorRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class ReadingPersistenceIntegrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:16");

    private static final ObjectMapper MAPPER =
        new ObjectMapper();

    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-23T08:00:00Z"),
        ZoneOffset.UTC
    );

    private static HikariDataSource dataSource;

    @BeforeAll
    static void setUp() {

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
    static void tearDown() {

        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void createsRequiredTablesAndSeedsFiveSensors()
        throws Exception {

        Set<String> tables = new HashSet<>();

        String tableSql = """
        SELECT table_name
        FROM information_schema.tables
        WHERE table_schema = 'public'
            AND table_type = 'BASE TABLE'
        """;

        try (
            Connection connection = dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(tableSql);

            ResultSet result = statement.executeQuery()
        ) {

            while (result.next()) {
                tables.add(result.getString("table_name"));
            }
        }

        Set<String> expectedTables = Set.of(
            "users",
            "sensors",
            "thresholds",
            "readings",
            "alerts"
        );

        assertTrue(
            tables.containsAll(expectedTables),
            "Flyway must create all required tables"
        );

        List<String> sensorIds = new ArrayList<>();

        String sensorSql = """
        SELECT id
        FROM sensors
        ORDER BY id
        """;

        try (
            Connection connection = dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sensorSql);

            ResultSet result = statement.executeQuery()
        ) {

            while (result.next()) {
                sensorIds.add(result.getString("id"));
            }
        }

        assertEquals(
            List.of(
                "S-001",
                "S-002",
                "S-003",
                "S-004",
                "S-005"
            ),
            sensorIds
        );
    }
    @Test
    void authenticatesSensorWithCorrectToken()
        throws Exception {

        JdbcSensorRepository repository =
            new JdbcSensorRepository(dataSource);

        assertTrue(
            repository.authenticate(
                "S-001",
                "demo-token-s001"
            )
        );
    }

    @Test
    void rejectsSensorWithIncorrectToken()
        throws Exception {

        JdbcSensorRepository repository =
            new JdbcSensorRepository(dataSource);

        assertFalse(
            repository.authenticate(
                "S-001",
                "wrong-token"
            )
        );
    }

    @Test
    void rejectsUnknownSensor()
        throws Exception {

        JdbcSensorRepository repository =
            new JdbcSensorRepository(dataSource);

        assertFalse(
            repository.authenticate(
                "S-999",
                "test-token"
            )
        );
    }

    @Test
    void rejectsDisabledSensor()
        throws Exception {

        JdbcSensorRepository repository =
            new JdbcSensorRepository(dataSource);

        try {
            setSensorEnabled("S-005", false);

            assertFalse(
                repository.authenticate(
                    "S-005",
                    "demo-token-s005"
                )
            );

        } finally {
            setSensorEnabled("S-005", true);
        }
    }


    @Test
    void savesValidReadingAndAcknowledges() throws Exception {

        Instant measuredAt =
            CLOCK.instant().minusSeconds(10);

        withConnection((output, reader) -> {

            authenticate(output, reader);

            send(
                output,
                "SENSOR_DATA",
                "2",
                measuredAt,
                """
                {
                    "temperature": -18.40,
                    "humidity": 62.50,
                    "doorOpen": true
                }
                """
            );

            assertAck(read(reader), "2");

            assertReading(
                measuredAt,
                new BigDecimal("-18.40"),
                new BigDecimal("62.50"),
                true
            );
        });
    }

    @Test
    void savesReadingWithoutOptionalFields()
        throws Exception {

        Instant measuredAt =
            CLOCK.instant().minusSeconds(20);

        withConnection((output, reader) -> {

            authenticate(output, reader);

            send(
                output,
                "SENSOR_DATA",
                "2",
                measuredAt,
                """
                {"temperature": -20.25}
                """
            );

            assertAck(read(reader), "2");

            assertReading(
                measuredAt,
                new BigDecimal("-20.25"),
                null,
                false
            );
        });
    }

    @Test
    void acknowledgesDuplicateReadingWithoutSavingAgain()
        throws Exception {

        Instant measuredAt =
            CLOCK.instant().minusSeconds(30);

        withConnection((output, reader) -> {

            authenticate(output, reader);

            send(
                output,
                "SENSOR_DATA",
                "2",
                measuredAt,
                """
                {"temperature": -18.40}
                """
            );

            assertAck(read(reader), "2");

            send(
                output,
                "SENSOR_DATA",
                "3",
                measuredAt,
                """
                {"temperature": -19.00}
                """
            );

            assertAck(read(reader), "3");

            assertReading(
                measuredAt,
                new BigDecimal("-18.40"),
                null,
                false
            );
        });
    }

    private void setSensorEnabled(
        String sensorId,
        boolean enabled
    ) throws Exception {

        String sql = """
        UPDATE sensors
        SET enabled = ?
        WHERE id = ?
        """;

        try (
            Connection connection = dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setBoolean(1, enabled);
            statement.setString(2, sensorId);

            assertEquals(1, statement.executeUpdate());
        }
    }

    private void assertReading(
        Instant measuredAt,
        BigDecimal temperature,
        BigDecimal humidity,
        boolean doorOpen
    ) throws Exception {

        String sql = """
            SELECT *
            FROM readings
            WHERE sensor_id = ?
                AND measured_at = ?
            """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, "S-001");

            statement.setObject(
                2,
                measuredAt.atOffset(ZoneOffset.UTC)
            );

            try (ResultSet result = statement.executeQuery()) {

                assertTrue(result.next());

                assertEquals(
                    "S-001",
                    result.getString("sensor_id")
                );

                assertEquals(
                    temperature,
                    result.getBigDecimal("temperature")
                );

                assertEquals(
                    humidity,
                    result.getBigDecimal("humidity")
                );

                assertEquals(
                    doorOpen,
                    result.getBoolean("door_open")
                );

                assertEquals(
                    measuredAt,
                    result.getObject(
                        "measured_at",
                        OffsetDateTime.class
                    ).toInstant()
                );

                assertEquals(
                    CLOCK.instant(),
                    result.getObject(
                        "received_at",
                        OffsetDateTime.class
                    ).toInstant()
                );

                assertFalse(
                    result.next(),
                    "Duplicate reading must not be inserted"
                );
            }
        }
    }

    private void authenticate(
        OutputStream output,
        BufferedReader reader
    ) throws Exception {

        send(
            output,
            "AUTH",
            "1",
            CLOCK.instant(),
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

    private JsonNode read(BufferedReader reader)
        throws Exception {

        String line = reader.readLine();

        assertNotNull(line);

        return MAPPER.readTree(line);
    }

    private void assertAck(
        JsonNode response,
        String refId
    ) {

        assertEquals(
            "ACK",
            response.path("type").asText()
        );

        assertEquals(
            refId,
            response.path("payload")
                .path("refId").asText()
        );
    }

    private void withConnection(ConnectionTest test)
        throws Exception {

        ExecutorService executor =
            Executors.newSingleThreadExecutor();

        InetAddress loopback =
            InetAddress.getLoopbackAddress();

        try (
            ServerSocket listener =
                new ServerSocket(0, 1, loopback);

            Socket client =
                new Socket(loopback, listener.getLocalPort());

            Socket accepted = listener.accept();

            BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                    client.getInputStream(),
                    StandardCharsets.UTF_8
                )
            );

            OutputStream output = client.getOutputStream()
        ) {

            client.setSoTimeout(5000);

            executor.submit(
                new ClientHandler(
                    accepted,
                    new JdbcSensorRepository(dataSource),
                    new ReadingMessageHandler(
                        new JdbcReadingRepository(dataSource),
                        CLOCK
                    ),
                    CLOCK
                )
            );

            test.run(output, reader);

        } finally {
            executor.shutdownNow();

            executor.awaitTermination(
                5,
                TimeUnit.SECONDS
            );
        }
    }

    @FunctionalInterface
    private interface ConnectionTest {

        void run(
            OutputStream output,
            BufferedReader reader
        ) throws Exception;
    }
}
