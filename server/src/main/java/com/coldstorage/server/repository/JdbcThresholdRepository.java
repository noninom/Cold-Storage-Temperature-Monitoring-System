package com.coldstorage.server.repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;

public final class JdbcThresholdRepository
    implements ThresholdRepository {

    private final DataSource dataSource;

    public JdbcThresholdRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    @Override
    public Optional<Threshold> findBySensorId(
        String sensorId
    ) throws SQLException {

        String sql = """
            SELECT sensor_id,
                   min_temp,
                   max_temp,
                   breach_count,
                   hysteresis
            FROM thresholds
            WHERE sensor_id = ?
            """;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, sensorId);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    return Optional.empty();
                }

                Threshold threshold = new Threshold(
                    result.getString("sensor_id"),
                    result.getBigDecimal("min_temp"),
                    result.getBigDecimal("max_temp"),
                    result.getInt("breach_count"),
                    result.getBigDecimal("hysteresis")
                );

                return Optional.of(threshold);
            }
        }
    }
}
