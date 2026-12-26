package com.coldstorage.server.tcp;

import com.coldstorage.server.repository.SensorRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TcpServer {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(TcpServer.class);

    private static final int THREAD_POOL_SIZE = 64;

    private final int port;
    private final SensorRepository sensorRepository;
    private final ValidatedMessageHandler validatedMessageHandler;
    private final Clock clock;

    public TcpServer(
        int port,
        SensorRepository sensorRepository,
        ValidatedMessageHandler validatedMessageHandler,
        Clock clock
    ) {
        this.port = port;
        this.sensorRepository = sensorRepository;
        this.validatedMessageHandler = validatedMessageHandler;
        this.clock = clock;
    }

    public void start() throws IOException {

        ExecutorService threadPool =
            Executors.newFixedThreadPool(THREAD_POOL_SIZE);

        try (ServerSocket serverSocket = new ServerSocket(port)) {

            LOGGER.info("TCP Server started on port {}", port);

            while (!serverSocket.isClosed()) {

                Socket clientSocket = serverSocket.accept();

                threadPool.execute(
                    new ClientHandler(
                        clientSocket,
                        sensorRepository,
                        validatedMessageHandler,
                        clock
                    )
                );
            }

        } finally {
            threadPool.shutdown();
        }
    }
}
