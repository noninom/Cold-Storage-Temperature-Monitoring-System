package com.coldstorage.server.repository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;

public final class JdbcReadingRepository
    implements ReadingRepository {

    private final DataSource dataSource;

    public JdbcReadingRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean save(
        String sensorId,
        BigDecimal temperature,
        BigDecimal humidity,
        boolean doorOpen,
        Instant measuredAt,
        Instant receivedAt
    ) throws SQLException {

        String sql = """
            INSERT INTO readings (
                sensor_id,
                temperature,
                humidity,
                door_open,
                measured_at,
                received_at
            )
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (sensor_id, measured_at)
            DO NOTHING
            """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, sensorId);
            statement.setBigDecimal(2, temperature);

            if (humidity == null) {
                statement.setNull(3, Types.NUMERIC);
            } else {
                statement.setBigDecimal(3, humidity);
            }

            statement.setBoolean(4, doorOpen);

            statement.setObject(
                5,
                measuredAt.atOffset(ZoneOffset.UTC)
            );

            statement.setObject(
                6,
                receivedAt.atOffset(ZoneOffset.UTC)
            );

            return statement.executeUpdate() == 1;
        }
    }
}
