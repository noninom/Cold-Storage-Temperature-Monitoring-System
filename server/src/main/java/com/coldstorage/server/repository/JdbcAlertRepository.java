package com.coldstorage.server.repository;

import com.coldstorage.server.api.ApiRepository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class JdbcAlertRepository
    implements AlertRepository {

    private static final String UNIQUE_VIOLATION = "23505";

    private final DataSource dataSource;
    private final ApiRepository apiRepository;

    public JdbcAlertRepository(DataSource dataSource) {

        this.dataSource = Objects.requireNonNull(dataSource);

        this.apiRepository = new ApiRepository(dataSource);
    }

    @Override
    public Optional<Map<String, Object>> raise(
        NewAlert alert
    ) throws SQLException {

        String sql = """
            INSERT INTO alerts (
                sensor_id,
                type,
                severity,
                status,
                message,
                reason,
                value,
                threshold,
                raised_at
            )
            VALUES (?, ?, ?, 'ACTIVE', ?, NULL, ?, ?, ?)
            RETURNING id
            """;

        long alertId;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(
                1, alert.sensorId()
            );

            statement.setString(
                2, alert.type().name()
            );

            statement.setString(
                3, alert.severity().name()
            );

            statement.setString(
                4, alert.message()
            );

            statement.setBigDecimal(
                5, alert.value()
            );

            statement.setBigDecimal(
                6, alert.threshold()
            );

            statement.setObject(
                7,
                OffsetDateTime.ofInstant(
                    alert.raisedAt(),
                    ZoneOffset.UTC
                )
            );

            try (
                ResultSet result = statement.executeQuery()
            ) {

                if (!result.next()) {

                    throw new SQLException(
                        "Alert insertion did not return an ID"
                    );
                }

                alertId = result.getLong("id");
            }

        } catch (SQLException e) {

            if (UNIQUE_VIOLATION.equals(e.getSQLState())) {

                // An open alert already exists.
                return Optional.empty();
            }

            throw e;
        }

        return findAlert(alertId);
    }

    @Override
    public Optional<Map<String, Object>> resolveOpen(
        String sensorId,
        Type type,
        Instant resolvedAt
    ) throws SQLException {

        String sql = """
            UPDATE alerts
            SET status = 'RESOLVED',
                resolved_at = ?
            WHERE sensor_id = ?
              AND type = ?
              AND status IN ('ACTIVE', 'ACKNOWLEDGED')
            RETURNING id
            """;

        long alertId;

        try (
            Connection connection =
                dataSource.getConnection();

            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setObject(
                1,
                OffsetDateTime.ofInstant(
                    resolvedAt,
                    ZoneOffset.UTC
                )
            );

            statement.setString(
                2, sensorId
            );

            statement.setString(
                3, type.name()
            );

            try (
                ResultSet result = statement.executeQuery()
            ) {

                if (!result.next()) {

                    return Optional.empty();
                }

                alertId = result.getLong("id");
            }
        }

        return findAlert(alertId);
    }

    private Optional<Map<String, Object>> findAlert(
        long alertId
    ) throws SQLException {

        return Optional.of(
            apiRepository.findAlert(alertId)
                .orElseThrow(
                    () -> new SQLException(
                        "Alert not found after database update: "
                            + alertId
                    )
                )
        );
    }
}
