package com.coldstorage.server.tcp;

import com.coldstorage.server.repository.SensorAuthenticator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.time.Clock;
import java.time.ZoneOffset;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import com.coldstorage.server.protocol.ProtocolMessage;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class ClientHandlerIntegrationTest {

    private static final ObjectMapper MAPPER =
        new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-23T08:00:00Z"),
        ZoneOffset.UTC
    );

    private static final SensorAuthenticator AUTHENTICATOR =
        (sensorId, token) ->
            "S-001".equals(sensorId)
                && "test-token".equals(token);

    @Test
    void rejectsInvalidTemperatureAfterAuth()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            connection.send(
                message(
                    1,
                    "SENSOR_DATA",
                    "2",
                        CLOCK.instant(),
                    """
                    {"temperature":"abc"}
                    """
                )
            );

            assertError(
                connection.read(),
                "INVALID_MESSAGE",
                false
            );

            connection.send(
                message(
                    1,
                    "SENSOR_DATA",
                    "3",
                        CLOCK.instant(),
                    """
                    {"temperature":75}
                    """
                )
            );

            assertError(
                connection.read(),
                "VALUE_OUT_OF_RANGE",
                false
            );
        });
    }

    @Test
    void rejectsOldTimestampAfterAuth()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            connection.send(
                message(
                    1,
                    "SENSOR_DATA",
                    "2",
                        CLOCK.instant().minusSeconds(7200),
                    """
                    {"temperature":-18.4}
                    """
                )
            );

            assertError(
                connection.read(),
                "INVALID_TIMESTAMP",
                false
            );
        });
    }

    @Test
    void closesOnUnsupportedVersionAfterAuth()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            connection.send(
                message(
                    2,
                    "HEARTBEAT",
                    "2",
                        CLOCK.instant(),
                    "{}"
                )
            );

            assertError(
                connection.read(),
                "UNSUPPORTED_VERSION",
                true
            );

            assertNull(connection.reader().readLine());
        });
    }

    @Test
    void closesAfterTenConsecutiveErrors()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            for (int i = 0; i < 10; i++) {

                connection.send("hello");

                assertError(
                    connection.read(),
                    "INVALID_JSON",
                    false
                );
            }

            assertError(
                connection.read(),
                "TOO_MANY_ERRORS",
                true
            );

            assertNull(connection.reader().readLine());
        });
    }

    @Test
    void validMessageResetsConsecutiveErrors()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            for (int i = 0; i < 9; i++) {

                connection.send("hello");

                assertError(
                    connection.read(),
                    "INVALID_JSON",
                    false
                );
            }

            connection.send(
                message(
                    1,
                    "HEARTBEAT",
                    "2",
                        CLOCK.instant(),
                    "{}"
                )
            );

            assertAck(connection.read(), "2");
            connection.send("hello");

            assertError(
                connection.read(),
                "INVALID_JSON",
                false
            );

            connection.send(
                message(
                    1,
                    "FOO",
                    "3",
                        CLOCK.instant(),
                    "{}"
                )
            );

            JsonNode response = connection.read();

            assertError(
                response,
                "UNKNOWN_TYPE",
                false
            );

            assertEquals(
                "3",
                response.path("payload")
                    .path("refId").asText()
            );
        });
    }

    @Test
    void closesOnOversizedLine()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            byte[] oversized =
                "a".repeat(4097)
                    .getBytes(StandardCharsets.UTF_8);

            connection.output().write(oversized);
            connection.output().flush();

            assertError(
                connection.read(),
                "INVALID_MESSAGE",
                true
            );

            assertNull(connection.reader().readLine());
        });
    }

    @Test
    void rejectsRepeatedAuthAndKeepsSession()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            connection.send(
                message(
                    1,
                    "AUTH",
                    "2",
                        CLOCK.instant(),
                    """
                    {"sensorId":"S-002","token":"wrong-token"}
                    """
                )
            );

            assertError(
                connection.read(),
                "INVALID_MESSAGE",
                false
            );

            connection.send(
                message(
                    1,
                    "SENSOR_DATA",
                    "3",
                        CLOCK.instant(),
                    """
                    {"temperature":"abc"}
                    """
                )
            );

            assertError(
                connection.read(),
                "INVALID_MESSAGE",
                false
            );
        });
    }

    @Test
    void rejectsServerOnlyMessageTypes()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            int id = 2;

            for (String type : new String[] {
                "AUTH_ACK",
                "ACK",
                "ERROR"
            }) {

                connection.send(
                    message(
                        1,
                        type,
                        String.valueOf(id++),
                            CLOCK.instant(),
                        "{}"
                    )
                );

                assertError(
                    connection.read(),
                    "INVALID_MESSAGE",
                    false
                );
            }
        });
    }

    @Test
    void countsUnexpectedMessagesTowardsErrorLimit()
        throws Exception {

        withConnection(connection -> {

            authenticate(connection);

            for (int i = 0; i < 9; i++) {

                connection.send(
                    message(
                        1,
                        "AUTH",
                        String.valueOf(i + 2),
                            CLOCK.instant(),
                        """
                        {"sensorId":"S-001","token":"test-token"}
                        """
                    )
                );

                assertError(
                    connection.read(),
                    "INVALID_MESSAGE",
                    false
                );
            }

            connection.send(
                message(
                    1,
                    "ACK",
                    "11",
                        CLOCK.instant(),
                    "{}"
                )
            );

            assertError(
                connection.read(),
                "INVALID_MESSAGE",
                false
            );

            assertError(
                connection.read(),
                "TOO_MANY_ERRORS",
                true
            );

            assertNull(connection.reader().readLine());
        });
    }

    @Test
    @Disabled("Vector 5 - Task DATA_ANOMALY")
    void createsOutOfRangeAnomalyAlert() {
        fail("Implement DATA_ANOMALY OUT_OF_RANGE test");
    }


    @Test
    @Disabled("Vector 10 - Task Alert engine")
    void createsHighTemperatureAlertAfterTwoBreaches() {
        fail("Implement HIGH_TEMP creation test");
    }

    @Test
    @Disabled("Vector 11 - Task Alert engine")
    void resolvesHighTemperatureAlertAfterRecovery() {
        fail("Implement HIGH_TEMP resolution test");
    }

    @Test
    @Disabled("Vector 12 - Task Heartbeat timeout")
    void marksSensorOfflineAfterSessionTimeout() {
        fail("Implement heartbeat timeout and OFFLINE test");
    }

    @Test
    @Disabled("Vector 12 - Task Alert engine")
    void createsSensorOfflineAlert() {
        fail("Implement SENSOR_OFFLINE alert test");
    }

    @Test
    void handlesDatabaseErrorWithoutClosingConnection()
        throws Exception {

        AtomicInteger writeAttempts = new AtomicInteger();

        ReadingMessageHandler messageHandler =
            new ReadingMessageHandler(
                (
                    sensorId,
                    temperature,
                    humidity,
                    doorOpen,
                    measuredAt,
                    receivedAt
                ) -> {

                    if (writeAttempts.incrementAndGet() == 1) {
                        throw new SQLException(
                            "Simulated database failure"
                        );
                    }

                    return true;
                },
                CLOCK
            );

        withConnection(messageHandler, connection -> {

            authenticate(connection);

            connection.send(
                message(
                    1,
                    "SENSOR_DATA",
                    "2",
                    CLOCK.instant(),
                    """
                    {"temperature": -18.4}
                    """
                )
            );

            JsonNode response = connection.read();

            assertError(
                response,
                "INTERNAL_ERROR",
                false
            );

            assertEquals(
                "2",
                response.path("payload")
                    .path("refId").asText()
            );

            // The connection must remain open after a DB error.
            connection.send(
                message(
                    1,
                    "SENSOR_DATA",
                    "3",
                    CLOCK.instant().plusSeconds(1),
                    """
                    {"temperature": -18.5}
                    """
                )
            );

            assertAck(connection.read(), "3");

            // HEARTBEAT must be acknowledged without saving a reading.
            connection.send(
                message(
                    1,
                    "HEARTBEAT",
                    "4",
                    CLOCK.instant(),
                    "{}"
                )
            );

            assertAck(connection.read(), "4");

            assertEquals(2, writeAttempts.get());
        });
    }

    private void authenticate(TestConnection connection)
        throws Exception {

        connection.send(
            message(
                1,
                "AUTH",
                "1",
                    CLOCK.instant(),
                """
                {"sensorId":"S-001","token":"test-token"}
                """
            )
        );

        JsonNode response = connection.read();

        assertEquals(
            "AUTH_ACK",
            response.path("type").asText()
        );

        assertEquals(
            "OK",
            response.path("payload").path("status").asText()
        );
    }

    private String message(
        int version,
        String type,
        String id,
        Instant timestamp,
        String payload
    ) {

        return """
            {"v":%d,"type":"%s","id":"%s","ts":"%s","payload":%s}
            """.formatted(
            version,
            type,
            id,
            timestamp,
            payload.strip()
        ).strip();
    }

    private void assertError(
        JsonNode response,
        String code,
        boolean fatal
    ) {

        assertEquals(
            "ERROR",
            response.path("type").asText()
        );

        JsonNode payload = response.path("payload");

        assertEquals(code, payload.path("code").asText());
        assertEquals(fatal, payload.path("fatal").asBoolean());
    }

    private void assertAck(
        JsonNode response,
        String refId
    ) {
        assertEquals(
            "ACK",
            response.path("type").asText()
        );

        assertEquals(
            refId,
            response.path("payload")
                .path("refId").asText()
        );

        assertEquals(
            CLOCK.instant().toString(),
            response.path("ts").asText()
        );
    }

    private void withConnection(ConnectionTest test)
        throws Exception {

        withConnection(
            (sensorId, message) -> {
            },
            test
        );
    }

    private void withConnection(
        ValidatedMessageHandler messageHandler,
        ConnectionTest test
    ) throws Exception {

        ExecutorService executor =
            Executors.newSingleThreadExecutor();

        InetAddress loopback =
            InetAddress.getLoopbackAddress();

        try (
            ServerSocket listener =
                new ServerSocket(0, 1, loopback);

            Socket client =
                new Socket(
                    loopback,
                    listener.getLocalPort()
                );

            Socket accepted = listener.accept();

            BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                    client.getInputStream(),
                    StandardCharsets.UTF_8
                )
            );

            OutputStream output = client.getOutputStream()
        ) {

            client.setSoTimeout(3000);

            executor.submit(
                new ClientHandler(
                    accepted,
                    AUTHENTICATOR,
                    messageHandler,
                    CLOCK
                )
            );

            test.run(new TestConnection(reader, output));

        } finally {

            executor.shutdownNow();

            assertTrue(
                executor.awaitTermination(
                    5,
                    TimeUnit.SECONDS
                )
            );
        }
    }

    private record ForwardedMessage(
        String sensorId,
        ProtocolMessage message
    ) {
    }

    @FunctionalInterface
    private interface ConnectionTest {

        void run(TestConnection connection)
            throws Exception;
    }

    private record TestConnection(
        BufferedReader reader,
        OutputStream output
    ) {

        void send(String message) throws Exception {

            output.write(
                (message + "\n")
                    .getBytes(StandardCharsets.UTF_8)
            );

            output.flush();
        }

        JsonNode read() throws Exception {

            String line = reader.readLine();

            assertNotNull(line);

            return MAPPER.readTree(line);
        }
    }
    @Test
    void forwardsValidDataButNotRejectedData()
        throws Exception {

        BlockingQueue<ForwardedMessage> forwarded =
            new LinkedBlockingQueue<>();

        withConnection(
            (sensorId, message) ->
                forwarded.add(
                    new ForwardedMessage(sensorId, message)
                ),
            connection -> {

                authenticate(connection);

                connection.send(
                    message(
                        1,
                        "SENSOR_DATA",
                        "2",
                            CLOCK.instant(),
                        """
                        {"temperature":75}
                        """
                    )
                );

                assertError(
                    connection.read(),
                    "VALUE_OUT_OF_RANGE",
                    false
                );

                connection.send(
                    message(
                        1,
                        "SENSOR_DATA",
                        "3",
                            CLOCK.instant(),
                        """
                        {"temperature":-18.4}
                        """
                    )
                );


                assertAck(connection.read(), "3");
                ForwardedMessage received =
                    forwarded.poll(3, TimeUnit.SECONDS);

                assertNotNull(received);

                assertEquals("S-001", received.sensorId());

                assertEquals(
                    "3",
                    received.message().id()
                );

                assertNull(forwarded.poll());
            }
        );
    }
    @Test
    void keepsOriginalSensorIdAfterRepeatedAuth()
        throws Exception {

        BlockingQueue<ForwardedMessage> forwarded =
            new LinkedBlockingQueue<>();

        withConnection(
            (sensorId, message) ->
                forwarded.add(
                    new ForwardedMessage(sensorId, message)
                ),
            connection -> {

                authenticate(connection);

                connection.send(
                    message(
                        1,
                        "AUTH",
                        "2",
                            CLOCK.instant(),
                        """
                        {"sensorId":"S-002","token":"wrong-token"}
                        """
                    )
                );

                assertError(
                    connection.read(),
                    "INVALID_MESSAGE",
                    false
                );

                connection.send(
                    message(
                        1,
                        "HEARTBEAT",
                        "3",
                            CLOCK.instant(),
                        "{}"
                    )
                );

                assertAck(connection.read(), "3");
                ForwardedMessage received =
                    forwarded.poll(3, TimeUnit.SECONDS);

                assertNotNull(received);

                assertEquals("S-001", received.sensorId());

                assertEquals(
                    "3",
                    received.message().id()
                );

                assertNull(forwarded.poll());
            }
        );
    }
}
