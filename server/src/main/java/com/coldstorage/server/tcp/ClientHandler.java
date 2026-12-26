package com.coldstorage.server.tcp;

import com.coldstorage.server.protocol.MessageParser;
import com.coldstorage.server.protocol.MessageType;
import com.coldstorage.server.protocol.MessageValidator;
import com.coldstorage.server.protocol.ProtocolException;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.repository.SensorAuthenticator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.concurrent.TimeUnit;

public final class ClientHandler implements Runnable {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(ClientHandler.class);

    private static final ObjectMapper MAPPER =
        new ObjectMapper();

    private static final MessageParser PARSER =
        new MessageParser();

    private static final MessageValidator VALIDATOR =
        new MessageValidator();

    private static final int MAX_LINE_BYTES = 4096;
    private static final int AUTH_TIMEOUT_MS = 5000;
    private static final int HEARTBEAT_INTERVAL_MS = 10000;
    private static final int SESSION_TIMEOUT_MS = 30000;
    private static final int MAX_CONSECUTIVE_ERRORS = 10;

    private final Socket clientSocket;
    private final SensorAuthenticator sensorRepository;
    private final ValidatedMessageHandler validatedMessageHandler;
    private final Clock clock;

    private String authenticatedSensorId;

    private final long connectionStartedAt =
        System.nanoTime();

    public ClientHandler(
        Socket clientSocket,
        SensorAuthenticator sensorRepository
    ) {
        this(
            clientSocket,
            sensorRepository,
            (sensorId, message) -> LOGGER.debug(
                "Validated message received: {} from {}",
                message.type(),
                sensorId
            )
        );
    }

    public ClientHandler(
        Socket clientSocket,
        SensorAuthenticator sensorRepository,
        ValidatedMessageHandler validatedMessageHandler
    ) {
        this(
            clientSocket,
            sensorRepository,
            validatedMessageHandler,
            Clock.systemUTC()
        );
    }

    public ClientHandler(
        Socket clientSocket,
        SensorAuthenticator sensorRepository,
        ValidatedMessageHandler validatedMessageHandler,
        Clock clock
    ) {
        this.clientSocket = clientSocket;
        this.sensorRepository = sensorRepository;
        this.validatedMessageHandler = validatedMessageHandler;
        this.clock = clock;
    }

    enum MessageResult {
        SUCCESS,
        RETRY,
        CLOSE
    }

    @Override
    public void run() {

        try (
            Socket socket = clientSocket;
            InputStream input = new BufferedInputStream(
                socket.getInputStream());
            OutputStream output = socket.getOutputStream()
        ) {

            LOGGER.info(
                "Client connected: {}",
                socket.getRemoteSocketAddress()
            );

            ByteArrayOutputStream buffer =
                new ByteArrayOutputStream();

            int consecutiveErrors = 0;

            while (true) {

                boolean authenticated =
                    authenticatedSensorId != null;

                if (!authenticated) {

                    long elapsed = System.nanoTime()
                        - connectionStartedAt;

                    long remaining = TimeUnit.MILLISECONDS
                        .toNanos(AUTH_TIMEOUT_MS) - elapsed;

                    if (remaining <= 0) {

                        sendError(
                            output,
                            null,
                            "TIMEOUT",
                            "AUTH timeout",
                            true
                        );

                        return;
                    }

                    socket.setSoTimeout((int) Math.max(
                        1,
                        TimeUnit.NANOSECONDS.toMillis(remaining)
                    ));
                }

                int value;

                try {
                    value = input.read();

                } catch (SocketTimeoutException e) {

                    sendError(
                        output,
                        null,
                        "TIMEOUT",
                        "Connection timeout",
                        true
                    );

                    return;
                }

                if (value == -1) {
                    break;
                }

                if (value == '\n') {

                    LOGGER.debug(
                        "Received message: {} bytes",
                        buffer.size()
                    );

                    MessageResult result = handleMessage(
                        buffer.toByteArray(),
                        output
                    );

                    if (result == MessageResult.CLOSE) {
                        return;
                    }

                    if (result == MessageResult.SUCCESS) {

                        consecutiveErrors = 0;

                        if (!authenticated) {
                            socket.setSoTimeout(
                                SESSION_TIMEOUT_MS
                            );
                        }

                    } else {

                        consecutiveErrors++;

                        if (consecutiveErrors
                            >= MAX_CONSECUTIVE_ERRORS) {

                            sendError(
                                output,
                                null,
                                "TOO_MANY_ERRORS",
                                "Too many consecutive errors",
                                true
                            );

                            return;
                        }
                    }

                    buffer.reset();

                } else {

                    if (buffer.size() >= MAX_LINE_BYTES) {

                        sendError(
                            output,
                            null,
                            "INVALID_MESSAGE",
                            "Message exceeds 4096 bytes",
                            true
                        );

                        LOGGER.warn(
                            "Message exceeds maximum line size"
                        );

                        return;
                    }

                    buffer.write(value);
                }
            }

        } catch (IOException e) {

            LOGGER.warn("Client connection error", e);

        } finally {

            LOGGER.info(
                "Client disconnected: {}",
                clientSocket.getRemoteSocketAddress()
            );
        }
    }

    MessageResult handleMessage(
        byte[] data,
        OutputStream output
    ) throws IOException {

        ProtocolMessage message;

        try {

            message = VALIDATOR.validate(
                PARSER.parse(data),
                authenticatedSensorId != null,
                clock.instant()
            );

        } catch (ProtocolException e) {

            sendError(
                output,
                e.getRefId().orElse(null),
                e.getCode().name(),
                e.getMessage(),
                e.isFatal()
            );

            LOGGER.warn(
                "Rejected message: {}",
                e.getCode()
            );

            return e.isFatal()
                ? MessageResult.CLOSE
                : MessageResult.RETRY;
        }

        if (message.type() == MessageType.AUTH) {
            return authenticateSensor(message, output);
        }


        try {
            validatedMessageHandler.handle(
                authenticatedSensorId,
                message
            );

        } catch (SQLException e) {

            LOGGER.error(
                "Database error processing {} from sensor {}, refId={}",
                message.type(),
                authenticatedSensorId,
                message.id(),
                e
            );

            sendError(
                output,
                message.id(),
                "INTERNAL_ERROR",
                "Database error",
                false
            );

            return MessageResult.RETRY;
        }

        sendAck(output, message.id());

        return MessageResult.SUCCESS;
    }

    private MessageResult authenticateSensor(
        ProtocolMessage message,
        OutputStream output
    ) throws IOException {

        String sensorId =
            message.payload().path("sensorId").asText();

        String token =
            message.payload().path("token").asText();

        try {

            if (!sensorRepository.authenticate(
                sensorId,
                token
            )) {

                sendError(
                    output,
                    message.id(),
                    "AUTH_FAILED",
                    "Authentication failed",
                    true
                );

                LOGGER.warn("Sensor authentication failed");

                return MessageResult.CLOSE;
            }

        } catch (SQLException e) {

            LOGGER.error(
                "Database authentication error for sensor {} from {}",
                sensorId,
                clientSocket.getRemoteSocketAddress(),
                e
            );

            sendError(
                output,
                message.id(),
                "INTERNAL_ERROR",
                "Database error",
                false
            );

            return MessageResult.RETRY;
        }

        sendAuthAck(output, message.id());

        authenticatedSensorId = sensorId;

        LOGGER.info(
            "Sensor authenticated: {} from {}",
            sensorId,
            clientSocket.getRemoteSocketAddress()
        );

        return MessageResult.SUCCESS;
    }

    private void sendAuthAck(
        OutputStream output,
        String refId
    ) throws IOException {

        ObjectNode response = MAPPER.createObjectNode();

        response.put("v", 1);
        response.put("type", "AUTH_ACK");
        response.put("ts", clock.instant().toString());

        ObjectNode payload = response.putObject("payload");

        payload.put("refId", refId);
        payload.put("status", "OK");

        payload.put(
            "heartbeatIntervalMs",
            HEARTBEAT_INTERVAL_MS
        );

        payload.put(
            "sessionTimeoutMs",
            SESSION_TIMEOUT_MS
        );

        sendResponse(output, response);
    }

    private void sendAck(
        OutputStream output,
        String refId
    ) throws IOException {

        ObjectNode response = MAPPER.createObjectNode();

        response.put("v", 1);
        response.put("type", "ACK");
        response.put("ts", clock.instant().toString());

        ObjectNode payload = response.putObject("payload");

        payload.put("refId", refId);

        sendResponse(output, response);
    }

    private void sendError(
        OutputStream output,
        String refId,
        String code,
        String message,
        boolean fatal
    ) throws IOException {

        ObjectNode response = MAPPER.createObjectNode();

        response.put("v", 1);
        response.put("type", "ERROR");
        response.put("ts", clock.instant().toString());

        ObjectNode payload = response.putObject("payload");

        if (refId != null) {
            payload.put("refId", refId);
        }

        payload.put("code", code);
        payload.put("message", message);
        payload.put("fatal", fatal);

        sendResponse(output, response);
    }

    private void sendResponse(
        OutputStream output,
        ObjectNode response
    ) throws IOException {

        output.write(MAPPER.writeValueAsBytes(response));
        output.write('\n');
        output.flush();
    }
}
