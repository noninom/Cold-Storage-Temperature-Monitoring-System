package com.coldstorage.server.api;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Chạy {@link ApiIntegrationTestBase} trên PostgreSQL 16 (Testcontainers); tự bỏ qua khi máy không có Docker. */
@Testcontainers(disabledWithoutDocker = true)
class ApiIntegrationTest extends ApiIntegrationTestBase {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    private static HikariDataSource pool;

    @Override
    protected synchronized DataSource dataSource() {
        if (pool == null) {
            HikariConfig cfg = new HikariConfig();
            cfg.setJdbcUrl(POSTGRES.getJdbcUrl());
            cfg.setUsername(POSTGRES.getUsername());
            cfg.setPassword(POSTGRES.getPassword());
            cfg.setMaximumPoolSize(10);
            pool = new HikariDataSource(cfg);
            Flyway.configure().dataSource(pool).locations("classpath:db/migration").load().migrate();
        }
        return pool;
    }

    @AfterAll
    static synchronized void closePool() {
        if (pool != null) {
            pool.close();
            pool = null;
        }
    }
}
