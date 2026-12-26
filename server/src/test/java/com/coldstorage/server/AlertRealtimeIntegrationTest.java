package com.coldstorage.server;

import com.coldstorage.server.alert.AlertEngine;
import com.coldstorage.server.api.ApiConfig;
import com.coldstorage.server.api.ApiServer;
import com.coldstorage.server.auth.AuthService;
import com.coldstorage.server.auth.PasswordHasher;
import com.coldstorage.server.repository.JdbcAlertRepository;
import com.coldstorage.server.repository.JdbcThresholdRepository;
import com.coldstorage.server.repository.JdbcUserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class AlertRealtimeIntegrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:16");

    private static final String SENSOR_ID = "S-001";

    private static final String ADMIN_USERNAME =
        "t3-realtime-admin";

    private static final String ADMIN_PASSWORD =
        "test-password";

    private static final String JWT_SECRET =
        "test-secret-for-t3-realtime-123456";

    private static final ObjectMapper MAPPER =
        new ObjectMapper();

    private static final Instant NOW =
        Instant.parse("2026-12-23T08:00:00Z");

    private static final Clock CLOCK =
        Clock.fixed(NOW, ZoneOffset.UTC);

    private static HikariDataSource dataSource;

    private ApiServer api;
    private AlertEngine engine;
    private HttpClient http;
    private String baseUrl;
    private Instant readingTime;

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
    void setUp() throws Exception {

        PasswordHasher hasher = new PasswordHasher();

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
                WHERE username = 't3-realtime-admin'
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

            String userSql = """
                INSERT INTO users (
                    username,
                    password_hash,
                    role
                )
                VALUES (?, ?, 'ADMIN')
                """;

            try (
                PreparedStatement userStatement =
                    connection.prepareStatement(userSql)
            ) {

                userStatement.setString(
                    1,
                    ADMIN_USERNAME
                );

                userStatement.setString(
                    2,
                    hasher.hash(ADMIN_PASSWORD)
                );

                assertEquals(
                    1,
                    userStatement.executeUpdate()
                );
            }
        }

        AuthService authService = new AuthService(
            new JdbcUserRepository(dataSource),
            hasher,
            JWT_SECRET,
            CLOCK
        );

        ApiConfig config = new ApiConfig(
            0,
            "127.0.0.1"
        );

        api = new ApiServer(
            config,
            dataSource,
            authService,
            CLOCK
        );

        engine = new AlertEngine(
            new JdbcThresholdRepository(dataSource),
            new JdbcAlertRepository(dataSource),
            api.events()
        );

        api.onThresholdChanged(
            engine::onThresholdChanged
        );

        api.start();

        baseUrl = "http://127.0.0.1:" + api.port();

        http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

        readingTime = NOW.minusSeconds(30);
    }

    @AfterEach
    void tearDown() {

        if (api != null) {
            api.close();
        }
    }

    @Test
    void httpThresholdUpdateRefreshesCacheAndPublishesRealAlerts()
        throws Exception {

        String token = login();

        WsProbe probe = new WsProbe();

        WebSocket socket = connect(token, probe);

        try {

            awaitWebSocketClient();

            reading("-12.5");

            assertEquals(0, alertCount(token));

            Response updated = request(
                "PUT",
                "/api/v1/sensors/S-001/threshold",
                token,
                """
                {
                    "minTemp": -25,
                    "maxTemp": -10,
                    "breachCount": 2,
                    "hysteresis": 0.5
                }
                """
            );

            assertEquals(200, updated.status());

            assertEquals(
                -10.0,
                updated.body()
                    .path("maxTemp")
                    .asDouble(),
                0.0001
            );

            reading("-12.5");

            assertEquals(0, alertCount(token));

            reading("-8");

            assertEquals(0, alertCount(token));

            reading("-8");

            JsonNode raised = receive(probe);

            assertEquals(
                "alert.raised",
                raised.path("event").asText()
            );

            assertTrue(
                raised.path("ts")
                    .asText()
                    .endsWith("Z")
            );

            assertEquals(
                SENSOR_ID,
                raised.at("/data/sensorId").asText()
            );

            assertEquals(
                "HIGH_TEMP",
                raised.at("/data/type").asText()
            );

            assertEquals(
                "WARNING",
                raised.at("/data/severity").asText()
            );

            assertEquals(
                "ACTIVE",
                raised.at("/data/status").asText()
            );

            assertEquals(
                -8.0,
                raised.at("/data/value").asDouble(),
                0.0001
            );

            assertEquals(
                -10.0,
                raised.at("/data/threshold").asDouble(),
                0.0001
            );

            assertTrue(
                raised.at("/data/reason").isNull()
            );

            assertFullPayload(
                raised.path("data")
            );

            long alertId =
                raised.at("/data/id").asLong();

            Response stored = request(
                "GET",
                "/api/v1/alerts/" + alertId,
                token,
                null
            );

            assertEquals(200, stored.status());

            assertEquals(
                stored.body(),
                raised.path("data")
            );

            reading("-10.2");

            assertNull(
                probe.messages.poll(
                    300,
                    TimeUnit.MILLISECONDS
                )
            );

            reading("-10.5");

            JsonNode resolved = receive(probe);

            assertEquals(
                "alert.updated",
                resolved.path("event").asText()
            );

            assertEquals(
                alertId,
                resolved.at("/data/id").asLong()
            );

            assertEquals(
                "RESOLVED",
                resolved.at("/data/status").asText()
            );

            assertTrue(
                resolved.at("/data/resolvedAt")
                    .asText()
                    .endsWith("Z")
            );

            Response storedResolved = request(
                "GET",
                "/api/v1/alerts/" + alertId,
                token,
                null
            );

            assertEquals(
                200,
                storedResolved.status()
            );

            assertEquals(
                storedResolved.body(),
                resolved.path("data")
            );

            assertEquals(1, alertCount(token));

        } finally {

            socket.abort();
        }
    }

    @Test
    void rejectedThresholdUpdateDoesNotResetBreachCounter()
        throws Exception {

        String token = login();

        reading("-12.5");

        assertEquals(0, alertCount(token));

        Response rejected = request(
            "PUT",
            "/api/v1/sensors/S-001/threshold",
            token,
            """
            {
                "minTemp": -15,
                "maxTemp": -15,
                "breachCount": 2,
                "hysteresis": 0.5
            }
            """
        );

        assertEquals(400, rejected.status());

        assertEquals(
            "VALIDATION_ERROR",
            rejected.body()
                .at("/error/code")
                .asText()
        );

        reading("-12.5");

        assertEquals(1, alertCount(token));

        Response alerts = request(
            "GET",
            "/api/v1/alerts?sensorId=S-001",
            token,
            null
        );

        assertEquals(200, alerts.status());

        JsonNode alert =
            alerts.body().path("items").get(0);

        assertEquals(
            "HIGH_TEMP",
            alert.path("type").asText()
        );

        assertEquals(
            -15.0,
            alert.path("threshold").asDouble(),
            0.0001
        );
    }

    private void reading(
        String temperature
    ) throws Exception {

        readingTime =
            readingTime.plusSeconds(2);

        engine.onReading(
            SENSOR_ID,
            new BigDecimal(temperature),
            readingTime,
            NOW
        );
    }

    private int alertCount(
        String token
    ) throws Exception {

        Response response = request(
            "GET",
            "/api/v1/alerts?sensorId=S-001",
            token,
            null
        );

        assertEquals(200, response.status());

        return response.body()
            .path("total")
            .asInt();
    }

    private String login() throws Exception {

        Response response = request(
            "POST",
            "/api/v1/auth/login",
            null,
            """
            {
                "username": "t3-realtime-admin",
                "password": "test-password"
            }
            """
        );

        assertEquals(200, response.status());

        String token = response.body()
            .path("token")
            .asText();

        assertFalse(token.isBlank());

        return token;
    }

    private Response request(
        String method,
        String path,
        String token,
        String body
    ) throws Exception {

        HttpRequest.Builder builder =
            HttpRequest.newBuilder(
                URI.create(baseUrl + path)
            ).timeout(
                Duration.ofSeconds(5)
            );

        if (token != null) {

            builder.header(
                "Authorization",
                "Bearer " + token
            );
        }

        if (body != null) {

            builder.header(
                "Content-Type",
                "application/json"
            );
        }

        builder.method(
            method,
            body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(
                body,
                StandardCharsets.UTF_8
            )
        );

        HttpResponse<String> response = http.send(
            builder.build(),
            HttpResponse.BodyHandlers.ofString(
                StandardCharsets.UTF_8
            )
        );

        JsonNode json =
            response.body().isEmpty()
                ? null
                : MAPPER.readTree(response.body());

        return new Response(
            response.statusCode(),
            json
        );
    }

    private WebSocket connect(
        String token,
        WsProbe probe
    ) throws Exception {

        URI uri = URI.create(
            "ws://127.0.0.1:"
                + api.port()
                + "/ws?token="
                + token
        );

        return http.newWebSocketBuilder()
            .buildAsync(uri, probe)
            .get(5, TimeUnit.SECONDS);
    }

    private void awaitWebSocketClient()
        throws InterruptedException {

        long deadline =
            System.nanoTime()
                + TimeUnit.SECONDS.toNanos(5);

        while (api.webSocketClients() != 1) {

            if (System.nanoTime() >= deadline) {

                throw new AssertionError(
                    "WebSocket client was not registered"
                );
            }

            Thread.sleep(20);
        }
    }

    private JsonNode receive(
        WsProbe probe
    ) throws Exception {

        String message = probe.messages.poll(
            5,
            TimeUnit.SECONDS
        );

        assertNotNull(
            message,
            "Expected a WebSocket event"
        );

        return MAPPER.readTree(message);
    }

    private void assertFullPayload(
        JsonNode data
    ) {

        for (
            String field : List.of(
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
        )
        ) {

            assertTrue(
                data.has(field),
                "Missing alert field: " + field
            );
        }
    }

    private record Response(
        int status,
        JsonNode body
    ) {
    }

    private static final class WsProbe
        implements WebSocket.Listener {

        private final LinkedBlockingQueue<String>
            messages = new LinkedBlockingQueue<>();

        private final StringBuilder partial =
            new StringBuilder();

        @Override
        public void onOpen(WebSocket socket) {

            socket.request(1);
        }

        @Override
        public CompletionStage<?> onText(
            WebSocket socket,
            CharSequence data,
            boolean last
        ) {

            partial.append(data);

            if (last) {

                messages.add(partial.toString());

                partial.setLength(0);
            }

            socket.request(1);

            return null;
        }
    }
}
