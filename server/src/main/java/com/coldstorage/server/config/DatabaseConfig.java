
package com.coldstorage.server.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

public final class DatabaseConfig {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(DatabaseConfig.class);

    private DatabaseConfig() {
    }

    public static HikariDataSource initialize() {

        HikariConfig config = createConfig(System.getenv());

        HikariDataSource dataSource;

        try {
            dataSource = new HikariDataSource(config);

        } catch (RuntimeException e) {
            LOGGER.error(
                "Failed to initialize database connection pool",
                e
            );
            throw e;
        }

        try {
            LOGGER.info("Starting database migration");

            Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

            LOGGER.info("Database migration completed");

            return dataSource;

        } catch (RuntimeException e) {
            LOGGER.error(
                "Database migration failed. Server startup aborted",
                e
            );

            dataSource.close();

            throw e;
        }
    }

    static HikariConfig createConfig(
        Map<String, String> environment
    ) {
        String host = environment.get("POSTGRES_HOST");

        if (host == null || host.isBlank()) {
            host = "localhost";
        }

        String port = environment.getOrDefault(
            "POSTGRES_PORT", "5432"
        );

        String database = environment.getOrDefault(
            "POSTGRES_DB", "coldstorage"
        );

        String user = environment.getOrDefault(
            "POSTGRES_USER", "coldstorage"
        );

        String password = requireEnvironment(
            environment, "POSTGRES_PASSWORD"
        );

        String jdbcUrl = "jdbc:postgresql://"
            + host + ":" + port + "/" + database;

        HikariConfig config = new HikariConfig();

        config.setJdbcUrl(jdbcUrl);
        config.setUsername(user);
        config.setPassword(password);
        config.setPoolName("coldstorage-db");

        return config;
    }

    private static String requireEnvironment(
        Map<String, String> environment,
        String name
    ) {
        String value = environment.get(name);

        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                name + " is required"
            );
        }

        return value;
    }
}
