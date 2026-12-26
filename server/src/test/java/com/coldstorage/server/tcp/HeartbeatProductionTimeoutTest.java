package com.coldstorage.server.tcp;

import com.coldstorage.server.repository.SensorAuthenticator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeartbeatProductionTimeoutTest {

    private static final ObjectMapper MAPPER =
        new ObjectMapper();

    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-23T08:00:00Z"),
        ZoneOffset.UTC
    );

    private static final SensorAuthenticator AUTHENTICATOR =
        (sensorId, token) ->
            "S-001".equals(sensorId)
                && "demo-token-s001".equals(token);

    @Test
    void closesUnauthenticatedConnectionAfterFiveSeconds()
        throws Exception {

        withConnection((client, reader, output) -> {

            client.setSoTimeout(9000);

            long startedAt = System.nanoTime();

            assertTimeout(reader);

            long elapsedMs = elapsedMillis(startedAt);

            assertTrue(
                elapsedMs >= 4000 && elapsedMs <= 9000,
                "Expected AUTH timeout around 5 seconds, actual: "
                    + elapsedMs + " ms"
            );
        });
    }

    @Test
    void closesIncompleteMessageAtThirtySecondDeadline()
        throws Exception {

        withConnection((client, reader, output) -> {

            client.setSoTimeout(10000);

            writeRaw(output, """
                {"v":1,"type":"AUTH","id":"1","ts":"%s","payload":{"sensorId":"S-001","token":"demo-token-s001"}}
                """.formatted(CLOCK.instant()));

            JsonNode authAck = read(reader);

            assertEquals(
                "AUTH_ACK",
                authAck.path("type").asText()
            );

            assertEquals(
                10000,
                authAck.path("payload")
                    .path("heartbeatIntervalMs").asInt()
            );

            assertEquals(
                30000,
                authAck.path("payload")
                    .path("sessionTimeoutMs").asInt()
            );

            long startedAt = System.nanoTime();

            writeRaw(output, "{");

            Thread.sleep(10000);

            writeRaw(output, " ");

            Thread.sleep(10000);

            writeRaw(output, " ");

            client.setSoTimeout(15000);

            assertTimeout(reader);

            long elapsedMs = elapsedMillis(startedAt);

            assertTrue(
                elapsedMs >= 27000 && elapsedMs <= 38000,
                "Expected timeout around 30 seconds, actual: "
                    + elapsedMs + " ms"
            );
        });
    }

    private void withConnection(ConnectionTest test)
        throws Exception {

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

            OutputStream output =
                client.getOutputStream()
        ) {

            executor.submit(
                new ClientHandler(
                    accepted,
                    AUTHENTICATOR,
                    (sensorId, message) -> { },
                    CLOCK
                )
            );

            test.run(client, reader, output);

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

    private void assertTimeout(
        BufferedReader reader
    ) throws Exception {

        JsonNode response = read(reader);

        assertEquals(
            "ERROR",
            response.path("type").asText()
        );

        assertEquals(
            "TIMEOUT",
            response.path("payload")
                .path("code").asText()
        );

        assertTrue(
            response.path("payload")
                .path("fatal").asBoolean()
        );

        assertNull(reader.readLine());
    }

    private JsonNode read(
        BufferedReader reader
    ) throws Exception {

        String line = reader.readLine();

        assertNotNull(line);

        return MAPPER.readTree(line);
    }

    private void writeRaw(
        OutputStream output,
        String data
    ) throws Exception {

        output.write(
            data.getBytes(StandardCharsets.UTF_8)
        );

        output.flush();
    }

    private long elapsedMillis(long startedAt) {

        return TimeUnit.NANOSECONDS.toMillis(
            System.nanoTime() - startedAt
        );
    }

    @FunctionalInterface
    private interface ConnectionTest {

        void run(
            Socket client,
            BufferedReader reader,
            OutputStream output
        ) throws Exception;
    }
}
