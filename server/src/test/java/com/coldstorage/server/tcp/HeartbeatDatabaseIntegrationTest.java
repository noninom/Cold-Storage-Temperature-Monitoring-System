package com.coldstorage.server.tcp;

import com.coldstorage.server.repository.JdbcSensorRepository;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class HeartbeatDatabaseIntegrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:16");

    @Test
    void marksSensorOfflineAfterSessionTimeout()
        throws Exception {

        HikariConfig config = new HikariConfig();

        config.setJdbcUrl(POSTGRES.getJdbcUrl());
        config.setUsername(POSTGRES.getUsername());
        config.setPassword(POSTGRES.getPassword());

        try (
            HikariDataSource dataSource =
                new HikariDataSource(config)
        ) {

            Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

            JdbcSensorRepository repository =
                new JdbcSensorRepository(dataSource);

            HeartbeatIntegrationTest.RecordingAlerts alerts =
                new HeartbeatIntegrationTest.RecordingAlerts();

            HeartbeatIntegrationTest.RecordingPublisher publisher =
                new HeartbeatIntegrationTest.RecordingPublisher();

            SessionRegistry registry =
                new SessionRegistry(
                    repository,
                    alerts,
                    publisher
                );

            Instant authAt =
                Instant.parse("2026-12-23T08:00:00Z");

            Instant heartbeatAt =
                authAt.plusSeconds(10);

            AtomicReference<Instant> now =
                new AtomicReference<>(authAt);

            Clock clock = new Clock() {

                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {

                    if (!ZoneOffset.UTC.equals(zone)) {

                        throw new IllegalArgumentException(
                            "Test clock uses UTC"
                        );
                    }

                    return this;
                }

                @Override
                public Instant instant() {
                    return now.get();
                }
            };

            assertEquals(
                new SensorState("OFFLINE", null),
                readState(dataSource)
            );

            try (
                HeartbeatIntegrationTest.Peer peer =
                    new HeartbeatIntegrationTest.Peer(
                        repository,
                        registry,
                        clock,
                        (sensorId, message) -> { },
                        5000,
                        3000,
                        5000
                    )
            ) {

                peer.authenticate();

                assertEquals(
                    new SensorState("ONLINE", authAt),
                    readState(dataSource)
                );

                assertEquals(1, publisher.events.size());

                publisher.assertStatus(
                    0,
                    "ONLINE",
                    authAt
                );

                now.set(heartbeatAt);

                peer.send("HEARTBEAT", "2", "{}");

                HeartbeatIntegrationTest.assertAck(
                    peer.read(),
                    "2"
                );

                assertEquals(
                    new SensorState("ONLINE", heartbeatAt),
                    readState(dataSource)
                );

                assertEquals(1, publisher.events.size());

                HeartbeatIntegrationTest.assertTimeout(peer);

                peer.awaitClosed();

                assertEquals(
                    new SensorState("OFFLINE", heartbeatAt),
                    readState(dataSource)
                );

                assertEquals(1, alerts.online.get());
                assertEquals(1, alerts.offline.get());

                assertEquals(2, publisher.events.size());

                publisher.assertStatus(
                    1,
                    "OFFLINE",
                    heartbeatAt
                );
            }

            assertTrue(
                !repository.markOffline(
                    HeartbeatIntegrationTest.SENSOR_ID
                ).changed()
            );

            assertTrue(
                repository.markOnline(
                    HeartbeatIntegrationTest.SENSOR_ID,
                    authAt
                ).changed()
            );

            assertTrue(
                !repository.markOnline(
                    HeartbeatIntegrationTest.SENSOR_ID,
                    heartbeatAt
                ).changed()
            );

            assertEquals(
                new SensorState("ONLINE", heartbeatAt),
                readState(dataSource)
            );

            assertTrue(
                repository.markOffline(
                    HeartbeatIntegrationTest.SENSOR_ID
                ).changed()
            );
        }
    }

    private SensorState readState(
        HikariDataSource dataSource
    ) throws Exception {

        String sql = """
            SELECT status, last_seen_at
            FROM sensors
            WHERE id = ?
            """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(
                1,
                HeartbeatIntegrationTest.SENSOR_ID
            );

            try (ResultSet result = statement.executeQuery()) {

                assertTrue(result.next());

                OffsetDateTime seen =
                    result.getObject(
                        "last_seen_at",
                        OffsetDateTime.class
                    );

                SensorState state = new SensorState(
                    result.getString("status"),
                    seen == null ? null : seen.toInstant()
                );

                assertTrue(!result.next());

                return state;
            }
        }
    }

    private record SensorState(
        String status,
        Instant lastSeen
    ) {
    }
}
