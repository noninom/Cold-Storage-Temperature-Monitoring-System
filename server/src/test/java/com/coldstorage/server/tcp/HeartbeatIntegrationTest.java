package com.coldstorage.server.tcp;

import com.coldstorage.server.alert.AlertService;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.realtime.RealtimePublisher;
import com.coldstorage.server.repository.SensorRepository;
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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeartbeatIntegrationTest {

    static final String SENSOR_ID = "S-001";
    static final String TOKEN = "demo-token-s001";

    static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-23T08:00:00Z"),
        ZoneOffset.UTC
    );

    private static final ObjectMapper MAPPER =
        new ObjectMapper();

    private static final int SESSION_MS = 3000;
    private static final int AUTH_MS = 5000;
    private static final int MESSAGE_MS = 5000;

    @Test
    void closesIfAuthNotReceivedBeforeDeadline()
        throws Exception {

        Fixture f = new Fixture();

        try (Peer peer = f.connect(500, SESSION_MS, MESSAGE_MS)) {

            assertTimeout(peer);
            peer.awaitClosed();

            assertFalse(f.repository.online);
            assertEquals(0, f.alerts.online.get());
            assertTrue(f.publisher.events.isEmpty());
            assertEquals(0, f.alerts.offline.get());
        }
    }

    @Test
    void marksOnlineOnAuthAndOfflineOnTimeout()
        throws Exception {

        Fixture f = new Fixture();

        try (Peer peer = f.connect(AUTH_MS, 1200, MESSAGE_MS)) {

            peer.authenticate();

            assertTrue(f.repository.online);
            assertEquals(CLOCK.instant(), f.repository.lastSeen);
            assertEquals(1, f.alerts.online.get());

            assertEquals(1, f.publisher.events.size());

            f.publisher.assertStatus(
                0,
                "ONLINE",
                CLOCK.instant()
            );

            assertTimeout(peer);
            peer.awaitClosed();

            assertFalse(f.repository.online);
            assertEquals(1, f.alerts.offline.get());
            assertEquals(CLOCK.instant(), f.repository.lastSeen);

            assertEquals(2, f.publisher.events.size());

            f.publisher.assertStatus(
                1,
                "OFFLINE",
                CLOCK.instant()
            );
        }
    }

    @Test
    void heartbeatAndSensorDataBothExtendSession()
        throws Exception {

        Fixture f = new Fixture();

        try (Peer peer = f.connect(AUTH_MS, SESSION_MS, MESSAGE_MS)) {

            peer.authenticate();

            Thread.sleep(1800);

            peer.send("HEARTBEAT", "2", "{}");

            assertAck(peer.read(), "2");

            Thread.sleep(1800);

            peer.send(
                "SENSOR_DATA",
                "3",
                "{\"temperature\":-18.4}"
            );

            assertAck(peer.read(), "3");

            Thread.sleep(1800);

            peer.send("HEARTBEAT", "4", "{}");

            assertAck(peer.read(), "4");

            assertTrue(f.repository.online);
            assertEquals(3, f.repository.updates.get());
            assertEquals(3, f.forwarded.get());
            assertEquals(1, f.publisher.events.size());
            assertEquals(0, f.alerts.offline.get());
        }
    }

    @Test
    void rejectedMessageDoesNotExtendSession()
        throws Exception {

        Fixture f = new Fixture();

        try (Peer peer = f.connect(AUTH_MS, SESSION_MS, MESSAGE_MS)) {

            peer.authenticate();

            Thread.sleep(1800);

            peer.send(
                "SENSOR_DATA",
                "2",
                "{\"temperature\":75}"
            );

            JsonNode error = peer.read();

            assertEquals(
                "ERROR",
                error.path("type").asText()
            );

            assertEquals(
                "VALUE_OUT_OF_RANGE",
                error.path("payload").path("code").asText()
            );

            assertFalse(
                error.path("payload").path("fatal").asBoolean()
            );

            assertEquals(0, f.repository.updates.get());
            assertEquals(0, f.forwarded.get());

            // Remaining session time is about 1.2 seconds.
            // A reset here would allow another 3 seconds.
            peer.client.setSoTimeout(2200);

            assertTimeout(peer);
            peer.awaitClosed();

            assertFalse(f.repository.online);
            assertEquals(1, f.alerts.offline.get());
        }
    }

    @Test
    void newerSessionWinsAndOldCleanupCannotMarkItOffline()
        throws Exception {

        Fixture f = new Fixture();

        try (Peer old = f.connect(AUTH_MS, MESSAGE_MS, MESSAGE_MS)) {

            old.authenticate();

            try (
                Peer replacement = f.connect(
                    AUTH_MS,
                    MESSAGE_MS,
                    MESSAGE_MS
                )
            ) {

                replacement.authenticate();

                assertNull(old.reader.readLine());

                old.awaitClosed();

                assertTrue(f.repository.online);
                assertEquals(0, f.alerts.offline.get());
                assertEquals(2, f.alerts.online.get());

                assertEquals(1, f.publisher.events.size());

                replacement.send("HEARTBEAT", "2", "{}");

                assertAck(replacement.read(), "2");

                assertEquals(1, f.repository.updates.get());
            }
        }

        assertFalse(f.repository.online);
        assertEquals(0, f.alerts.offline.get());

        assertEquals(2, f.publisher.events.size());

        f.publisher.assertStatus(
            1,
            "OFFLINE",
            CLOCK.instant()
        );
    }

    @Test
    void incompleteLineCannotKeepConnectionAlive()
        throws Exception {

        Fixture f = new Fixture();

        // The line deadline is shorter than the session deadline.
        try (Peer peer = f.connect(AUTH_MS, 7000, 1800)) {

            peer.authenticate();

            peer.writeRaw("{");

            Thread.sleep(500);

            peer.writeRaw(" ");

            Thread.sleep(500);

            peer.writeRaw(" ");

            // A timeout measured from the last byte would not
            // expire within this bounded read.
            peer.client.setSoTimeout(1300);

            assertTimeout(peer);
            peer.awaitClosed();

            assertFalse(f.repository.online);
            assertEquals(0, f.repository.updates.get());
            assertEquals(1, f.alerts.offline.get());
        }
    }

    @Test
    void ordinaryDisconnectMarksOfflineWithoutTimeoutAlert()
        throws Exception {

        Fixture f = new Fixture();

        try (Peer peer = f.connect(AUTH_MS, SESSION_MS, MESSAGE_MS)) {

            peer.authenticate();

            assertTrue(f.repository.online);
        }

        assertFalse(f.repository.online);
        assertEquals(0, f.alerts.offline.get());
    }

    static void assertTimeout(Peer peer) throws Exception {

        JsonNode error = peer.read();

        assertEquals(
            "ERROR",
            error.path("type").asText()
        );

        assertEquals(
            "TIMEOUT",
            error.path("payload").path("code").asText()
        );

        assertTrue(
            error.path("payload").path("fatal").asBoolean()
        );

        assertNull(peer.reader.readLine());
    }

    static void assertAck(JsonNode response, String id) {

        assertEquals(
            "ACK",
            response.path("type").asText()
        );

        assertEquals(
            id,
            response.path("payload").path("refId").asText()
        );
    }

    static final class RecordingAlerts implements AlertService {

        final AtomicInteger online = new AtomicInteger();
        final AtomicInteger offline = new AtomicInteger();

        @Override
        public void onSensorOnline(
            String sensorId,
            Instant occurredAt
        ) {

            online.incrementAndGet();
        }

        @Override
        public void onSensorOffline(
            String sensorId,
            Instant occurredAt
        ) {

            offline.incrementAndGet();
        }
    }

    private static final class MemoryRepository
        implements SensorRepository {

        volatile boolean online;
        volatile Instant lastSeen;

        final AtomicInteger updates = new AtomicInteger();

        @Override
        public boolean authenticate(
            String sensorId,
            String token
        ) {

            return SENSOR_ID.equals(sensorId)
                && TOKEN.equals(token);
        }

        @Override
        public StatusUpdate markOnline(
            String sensorId,
            Instant seenAt
        ) {

            boolean changed = !online;

            lastSeen = seenAt;
            online = true;

            return new StatusUpdate(changed, lastSeen);
        }

        @Override
        public void updateLastSeen(
            String sensorId,
            Instant seenAt
        ) {

            lastSeen = seenAt;

            updates.incrementAndGet();
        }

        @Override
        public StatusUpdate markOffline(String sensorId) {

            boolean changed = online;

            online = false;

            return new StatusUpdate(changed, lastSeen);
        }
    }

    record PublishedEvent(
        String event,
        JsonNode data
    ) {
    }

    static final class RecordingPublisher
        implements RealtimePublisher {

        final List<PublishedEvent> events =
            new CopyOnWriteArrayList<>();

        @Override
        public void publish(String event, Object data) {

            events.add(
                new PublishedEvent(
                    event,
                    MAPPER.valueToTree(data)
                )
            );
        }

        void assertStatus(
            int index,
            String status,
            Instant lastSeen
        ) {

            PublishedEvent event = events.get(index);

            assertEquals("sensor.status", event.event());

            assertEquals(3, event.data().size());

            assertEquals(
                SENSOR_ID,
                event.data().path("sensorId").asText()
            );

            assertEquals(
                status,
                event.data().path("status").asText()
            );

            assertTrue(
                event.data().path("lastSeenAt").isTextual()
            );

            assertEquals(
                lastSeen.toString(),
                event.data().path("lastSeenAt").asText()
            );
        }
    }

    private static final class Fixture {

        final MemoryRepository repository =
            new MemoryRepository();

        final RecordingAlerts alerts =
            new RecordingAlerts();

        final AtomicInteger forwarded =
            new AtomicInteger();

        final RecordingPublisher publisher =
            new RecordingPublisher();

        final SessionRegistry registry =
            new SessionRegistry(
                repository,
                alerts,
                publisher
            );

        Peer connect(
            int authMs,
            int sessionMs,
            int messageMs
        ) throws Exception {

            return new Peer(
                repository,
                registry,
                CLOCK,
                (String sensorId, ProtocolMessage message) ->
                    forwarded.incrementAndGet(),
                authMs,
                sessionMs,
                messageMs
            );
        }
    }

    static final class Peer implements AutoCloseable {

        final Socket client;
        final Socket accepted;
        final BufferedReader reader;
        final OutputStream output;
        final Clock clock;
        final ExecutorService executor;
        final Future<?> worker;

        Peer(
            SensorRepository repository,
            SessionRegistry registry,
            Clock clock,
            ValidatedMessageHandler handler,
            int authMs,
            int sessionMs,
            int messageMs
        ) throws Exception {

            this.clock = clock;

            InetAddress loopback =
                InetAddress.getLoopbackAddress();

            try (
                ServerSocket listener =
                    new ServerSocket(0, 1, loopback)
            ) {

                client = new Socket(
                    loopback,
                    listener.getLocalPort()
                );

                accepted = listener.accept();
            }

            client.setSoTimeout(10000);

            reader = new BufferedReader(
                new InputStreamReader(
                    client.getInputStream(),
                    StandardCharsets.UTF_8
                )
            );

            output = client.getOutputStream();

            executor = Executors.newSingleThreadExecutor();

            worker = executor.submit(
                new ClientHandler(
                    accepted,
                    repository,
                    handler,
                    clock,
                    registry,
                    authMs,
                    sessionMs,
                    messageMs
                )
            );
        }

        void authenticate() throws Exception {

            send(
                "AUTH",
                "1",
                """
                {"sensorId":"S-001","token":"demo-token-s001"}
                """
            );

            JsonNode response = read();

            assertEquals(
                "AUTH_ACK",
                response.path("type").asText()
            );

            JsonNode payload = response.path("payload");

            assertEquals(
                "OK",
                payload.path("status").asText()
            );

            assertEquals(
                10000,
                payload.path("heartbeatIntervalMs").asInt()
            );

            assertEquals(
                30000,
                payload.path("sessionTimeoutMs").asInt()
            );
        }

        void send(
            String type,
            String id,
            String payload
        ) throws Exception {

            writeRaw(
                """
                {"v":1,"type":"%s","id":"%s","ts":"%s","payload":%s}
                """.formatted(
                    type,
                    id,
                    clock.instant(),
                    payload.strip()
                )
            );
        }

        void writeRaw(String value) throws Exception {

            output.write(
                value.getBytes(StandardCharsets.UTF_8)
            );

            output.flush();
        }

        JsonNode read() throws Exception {

            String line = reader.readLine();

            assertNotNull(line);

            return MAPPER.readTree(line);
        }

        void awaitClosed() throws Exception {

            worker.get(5, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws Exception {

            try (
                Socket serverSide = accepted;
                Socket clientSide = client
            ) {

                clientSide.close();

                awaitClosed();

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
    }
}
