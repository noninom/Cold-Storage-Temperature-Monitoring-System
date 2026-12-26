package com.coldstorage.server.repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

public final class JdbcSensorRepository implements SensorRepository {

    private final DataSource dataSource;

    public JdbcSensorRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean authenticate(String sensorId, String token)
        throws SQLException {

        String sql = """
            SELECT id, auth_token, enabled
            FROM sensors
            WHERE id = ?
            """;

        try (
            Connection connection = dataSource.getConnection();
            PreparedStatement statement = connection.prepareStatement(sql)
        ) {
            statement.setString(1, sensorId);

            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return false;
                }

                String storedToken = result.getString("auth_token");
                boolean enabled = result.getBoolean("enabled");

                return enabled && token != null && token.equals(storedToken);
            }
        }
    }

    @Override
    public StatusUpdate markOnline(String sensorId, Instant seenAt)
        throws SQLException {

        String sql = """
            WITH old_sensor AS MATERIALIZED (
                SELECT id, status
                FROM sensors
                WHERE id = ?
                FOR UPDATE
            )
            UPDATE sensors AS s
            SET status = 'ONLINE', last_seen_at = ?
            FROM old_sensor
            WHERE s.id = old_sensor.id
            RETURNING old_sensor.status AS previous_status, s.last_seen_at
            """;

        try (
            Connection connection = dataSource.getConnection();
            PreparedStatement statement = connection.prepareStatement(sql)
        ) {
            statement.setString(1, sensorId);
            statement.setObject(2, OffsetDateTime.ofInstant(
                seenAt, ZoneOffset.UTC
            ));

            return readStatusUpdate(statement, "ONLINE");
        }
    }

    @Override
    public void updateLastSeen(String sensorId, Instant seenAt)
        throws SQLException {

        String sql = """
            UPDATE sensors
            SET last_seen_at = ?
            WHERE id = ?
            """;

        try (
            Connection connection = dataSource.getConnection();
            PreparedStatement statement = connection.prepareStatement(sql)
        ) {
            statement.setObject(1, OffsetDateTime.ofInstant(
                seenAt, ZoneOffset.UTC
            ));

            statement.setString(2, sensorId);

            if (statement.executeUpdate() != 1) {
                throw unexpectedRowCount();
            }
        }
    }

    @Override
    public StatusUpdate markOffline(String sensorId) throws SQLException {

        String sql = """
            WITH old_sensor AS MATERIALIZED (
                SELECT id, status
                FROM sensors
                WHERE id = ?
                FOR UPDATE
            )
            UPDATE sensors AS s
            SET status = 'OFFLINE'
            FROM old_sensor
            WHERE s.id = old_sensor.id
            RETURNING old_sensor.status AS previous_status, s.last_seen_at
            """;

        try (
            Connection connection = dataSource.getConnection();
            PreparedStatement statement = connection.prepareStatement(sql)
        ) {
            statement.setString(1, sensorId);

            return readStatusUpdate(statement, "OFFLINE");
        }
    }

    private StatusUpdate readStatusUpdate(
        PreparedStatement statement,
        String newStatus
    ) throws SQLException {

        try (ResultSet result = statement.executeQuery()) {

            if (!result.next()) {
                throw unexpectedRowCount();
            }

            String previousStatus = result.getString("previous_status");

            OffsetDateTime seen =
                result.getObject("last_seen_at", OffsetDateTime.class);

            StatusUpdate update = new StatusUpdate(
                !newStatus.equals(previousStatus),
                seen == null ? null : seen.toInstant()
            );

            if (result.next()) {
                throw unexpectedRowCount();
            }

            return update;
        }
    }

    private SQLException unexpectedRowCount() {

        return new SQLException(
            "Sensor status update affected an unexpected number of rows"
        );
    }
}
