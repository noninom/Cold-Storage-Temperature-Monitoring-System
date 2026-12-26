
package com.coldstorage.server.repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

public final class JdbcSensorRepository
    implements SensorRepository {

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
            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, sensorId);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    return false;
                }

                String storedToken =
                    result.getString("auth_token");

                boolean enabled =
                    result.getBoolean("enabled");

                return enabled
                    && token != null
                    && token.equals(storedToken);
            }
        }
    }
    @Override
    public void markOnline(
        String sensorId,
        Instant seenAt
    ) throws SQLException {

        String sql = """
        UPDATE sensors
        SET status = 'ONLINE',
            last_seen_at = ?
        WHERE id = ?
        """;

        updateSeenAt(sql, sensorId, seenAt);
    }

    @Override
    public void updateLastSeen(
        String sensorId,
        Instant seenAt
    ) throws SQLException {

        String sql = """
        UPDATE sensors
        SET last_seen_at = ?
        WHERE id = ?
        """;

        updateSeenAt(sql, sensorId, seenAt);
    }

    @Override
    public void markOffline(
        String sensorId
    ) throws SQLException {

        String sql = """
        UPDATE sensors
        SET status = 'OFFLINE'
        WHERE id = ?
        """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, sensorId);

            checkUpdatedRows(
                statement.executeUpdate()
            );
        }
    }

    private void updateSeenAt(
        String sql,
        String sensorId,
        Instant seenAt
    ) throws SQLException {

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setObject(
                1,
                OffsetDateTime.ofInstant(
                    seenAt,
                    ZoneOffset.UTC
                )
            );

            statement.setString(2, sensorId);

            checkUpdatedRows(
                statement.executeUpdate()
            );
        }
    }

    private void checkUpdatedRows(
        int updatedRows
    ) throws SQLException {

        if (updatedRows != 1) {

            throw new SQLException(
                "Sensor status update affected an unexpected number of rows"
            );
        }
    }
}
