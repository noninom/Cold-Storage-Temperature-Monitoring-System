package com.coldstorage.server.tcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.coldstorage.server.protocol.MessageType;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReadingPublishTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<Object[]> published = new ArrayList<>();

    private ProtocolMessage sample(Instant ts) throws Exception {
        return new ProtocolMessage(1, MessageType.SENSOR_DATA, "m1", ts,
                JSON.readTree("{\"temperature\":-18.4,\"humidity\":62.5,\"doorOpen\":true}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void publishesReadingNewAfterSave() throws Exception {
        Instant ts = Instant.parse("2026-12-21T08:30:00Z");
        ReadingMessageHandler h = new ReadingMessageHandler(
                (s, t, hu, d, m, r) -> true, Clock.systemUTC(), (e, d) -> published.add(new Object[] {e, d}));
        h.handle("S-001", sample(ts));
        assertEquals(1, published.size());
        assertEquals("reading.new", published.get(0)[0]);
        Map<String, Object> data = (Map<String, Object>) published.get(0)[1];
        assertEquals("S-001", data.get("sensorId"));
        assertEquals(0, new BigDecimal("-18.4").compareTo((BigDecimal) data.get("temperature")));
        assertEquals(true, data.get("doorOpen"));
        assertEquals("2026-12-21T08:30:00Z", data.get("measuredAt"));
    }

    @Test
    void doesNotPublishDuplicateOrWhenPublisherFails() throws Exception {
        ReadingMessageHandler dup = new ReadingMessageHandler(
                (s, t, hu, d, m, r) -> false, Clock.systemUTC(), (e, d) -> published.add(new Object[] {e, d}));
        dup.handle("S-001", sample(Instant.now()));
        assertTrue(published.isEmpty());
        ReadingMessageHandler failing = new ReadingMessageHandler(
                (s, t, hu, d, m, r) -> true, Clock.systemUTC(), (e, d) -> {
                    throw new IllegalStateException("boom");
                });
        failing.handle("S-001", sample(Instant.now())); // không ném ra ngoài
    }
}
