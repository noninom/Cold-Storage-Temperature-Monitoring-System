package com.coldstorage.server;

import com.coldstorage.server.alert.AlertService;
import com.coldstorage.server.api.ApiConfig;
import com.coldstorage.server.api.ApiServer;
import com.coldstorage.server.auth.AuthService;
import com.coldstorage.server.auth.PasswordHasher;
import com.coldstorage.server.auth.UserBootstrap;
import com.coldstorage.server.config.DatabaseConfig;
import com.coldstorage.server.repository.JdbcReadingRepository;
import com.coldstorage.server.repository.JdbcSensorRepository;
import com.coldstorage.server.repository.JdbcUserRepository;
import com.coldstorage.server.repository.ReadingRepository;
import com.coldstorage.server.repository.SensorRepository;
import com.coldstorage.server.repository.UserRepository;
import com.coldstorage.server.tcp.ReadingMessageHandler;
import com.coldstorage.server.tcp.TcpServer;
import com.coldstorage.server.tcp.ValidatedMessageHandler;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;

public final class ServerApplication {

    private ServerApplication() {
    }

    public static void main(String[] args) throws IOException {

        java.util.TimeZone.setDefault(
            java.util.TimeZone.getTimeZone("UTC")
        );

        try (
            HikariDataSource dataSource =
                DatabaseConfig.initialize()
        ) {

            Clock clock = Clock.systemUTC();

            Map<String, String> environment =
                System.getenv();

            UserRepository userRepository =
                new JdbcUserRepository(dataSource);

            PasswordHasher passwordHasher =
                new PasswordHasher();

            AuthService authService =
                AuthService.fromEnvironment(
                    userRepository,
                    passwordHasher,
                    environment,
                    clock
                );

            UserBootstrap userBootstrap =
                new UserBootstrap(
                    userRepository,
                    passwordHasher
                );

            try {

                userBootstrap.initialize(environment);

            } catch (SQLException e) {

                throw new IllegalStateException(
                    "Dashboard user initialization failed; SQLSTATE: "
                        + e.getSQLState()
                );
            }

            SensorRepository sensorRepository =
                new JdbcSensorRepository(dataSource);

            ReadingRepository readingRepository =
                new JdbcReadingRepository(dataSource);

            ApiServer apiServer = new ApiServer(
                ApiConfig.fromEnv(),
                dataSource,
                authService,
                clock
            );

            apiServer.start();

            ValidatedMessageHandler messageHandler =
                new ReadingMessageHandler(
                    readingRepository,
                    clock,
                    apiServer.events()
                );

            int tcpPort = Integer.parseInt(
                System.getenv().getOrDefault("TCP_PORT", "9000")
            );

            TcpServer tcpServer = new TcpServer(
                tcpPort,
                sensorRepository,
                messageHandler,
                clock,
                AlertService.noop(),
                apiServer.events()
            );

            try {

                tcpServer.start();

            } finally {

                apiServer.close();
            }
        }
    }
}
