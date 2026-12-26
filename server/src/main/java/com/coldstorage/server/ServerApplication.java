package com.coldstorage.server;

import com.coldstorage.server.config.DatabaseConfig;
import com.coldstorage.server.repository.JdbcReadingRepository;
import com.coldstorage.server.repository.JdbcSensorRepository;
import com.coldstorage.server.repository.ReadingRepository;
import com.coldstorage.server.repository.SensorRepository;
import com.coldstorage.server.tcp.ReadingMessageHandler;
import com.coldstorage.server.tcp.TcpServer;
import com.coldstorage.server.tcp.ValidatedMessageHandler;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.time.Clock;

public final class ServerApplication {

    private ServerApplication() {
    }

    public static void main(String[] args) throws IOException {

        try (
            HikariDataSource dataSource =
                DatabaseConfig.initialize()
        ) {

            SensorRepository sensorRepository =
                new JdbcSensorRepository(dataSource);

            ReadingRepository readingRepository =
                new JdbcReadingRepository(dataSource);

            Clock clock = Clock.systemUTC();

            ValidatedMessageHandler messageHandler =
                new ReadingMessageHandler(
                    readingRepository,
                    clock
                );

            int tcpPort = Integer.parseInt(
                System.getenv().getOrDefault("TCP_PORT", "9000")
            );

            TcpServer tcpServer = new TcpServer(
                tcpPort,
                sensorRepository,
                messageHandler,
                clock
            );

            tcpServer.start();
        }
    }
}
