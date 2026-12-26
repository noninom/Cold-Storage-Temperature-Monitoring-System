
package com.coldstorage.server.repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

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
}
