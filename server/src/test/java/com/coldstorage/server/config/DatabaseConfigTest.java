
package com.coldstorage.server.config;

import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DatabaseConfigTest {

    @Test
    void readsDatabaseConfigurationFromEnvironment() {

        Map<String, String> environment = Map.of(
            "POSTGRES_HOST", "db-server",
            "POSTGRES_PORT", "5433",
            "POSTGRES_DB", "testdb",
            "POSTGRES_USER", "testuser",
            "POSTGRES_PASSWORD", "test-password"
        );

        HikariConfig config =
            DatabaseConfig.createConfig(environment);

        assertEquals(
            "jdbc:postgresql://db-server:5433/testdb",
            config.getJdbcUrl()
        );

        assertEquals("testuser", config.getUsername());
        assertEquals("test-password", config.getPassword());
        assertEquals("coldstorage-db", config.getPoolName());
    }

    @Test
    void usesDefaultDatabaseConfiguration() {

        Map<String, String> environment = Map.of(
            "POSTGRES_HOST", "db-server",
            "POSTGRES_PASSWORD", "test-password"
        );

        HikariConfig config =
            DatabaseConfig.createConfig(environment);

        assertEquals(
            "jdbc:postgresql://db-server:5432/coldstorage",
            config.getJdbcUrl()
        );

        assertEquals(
            "coldstorage",
            config.getUsername()
        );
    }

    @Test
    void usesLocalhostWhenPostgresHostIsMissingOrBlank() {

        for (Map<String, String> environment : java.util.List.of(
            Map.of(
                "POSTGRES_PASSWORD", "test-password"
            ),
            Map.of(
                "POSTGRES_HOST", "",
                "POSTGRES_PASSWORD", "test-password"
            ),
            Map.of(
                "POSTGRES_HOST", " ",
                "POSTGRES_PASSWORD", "test-password"
            )
        )) {

            HikariConfig config =
                DatabaseConfig.createConfig(environment);

            assertEquals(
                "jdbc:postgresql://localhost:5432/coldstorage",
                config.getJdbcUrl()
            );
        }
    }
    @Test
    void rejectsMissingOrBlankPostgresPassword() {

        for (Map<String, String> environment : java.util.List.of(
            Map.of("POSTGRES_HOST", "db-server"),
            Map.of(
                "POSTGRES_HOST", "db-server",
                "POSTGRES_PASSWORD", " "
            )
        )) {

            IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                () -> DatabaseConfig.createConfig(environment)
            );

            assertEquals(
                "POSTGRES_PASSWORD is required",
                exception.getMessage()
            );
        }
    }
}
