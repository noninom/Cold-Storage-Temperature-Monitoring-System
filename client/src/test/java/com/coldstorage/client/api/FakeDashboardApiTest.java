package com.coldstorage.client.api;

import static org.junit.jupiter.api.Assertions.*;
import com.coldstorage.client.model.Alert;
import com.coldstorage.client.model.Page;
import com.coldstorage.client.model.ReadingHistory;
import com.coldstorage.client.model.RealtimeEvents;
import com.coldstorage.client.model.Sensor;
import com.coldstorage.client.model.UpdateThresholdRequest;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class FakeDashboardApiTest {
    @Test
    void readsAllFakeJsonResourcesIncludingNullLatestReading() {
        FakeDataResources r = new FakeDataResources();
        assertEquals("fake-jwt-token", r.login().token());
        assertEquals("admin", r.login().user().username());
        assertEquals(5, r.sensors().size());
        assertTrue(r.sensors().stream().anyMatch(s -> s.latestReading() == null),
            "phải có ít nhất một sensor có latestReading = null");
        assertEquals(2, r.alerts().size());
        assertEquals(1, r.summary().sensorsOffline());
        assertEquals(1, r.summary().criticalAlerts());
        assertFalse(r.readings().points().isEmpty());
        assertEquals(-25.0, r.threshold().minTemp());
        assertEquals("UP", r.read("health.json", java.util.Map.class).get("status"));
    }

    @Test
    void loginAndStartRealtimeEmitsReading() throws Exception {
        try (var api = new FakeDashboardApi()) {
            var r = api.login("admin", "admin123").get(5, TimeUnit.SECONDS);
            assertEquals("admin", r.user().username());
            CountDownLatch latch = new CountDownLatch(1);
            api.setOnReadingNew(ev -> {
                assertNotNull(ev.measuredAt());
                latch.countDown();
            });
            api.startRealtime();
            assertTrue(latch.await(10, TimeUnit.SECONDS), "phải nhận reading.new từ FakeDashboardApi");
        }
    }

    @Test
    void sensorsAlertsSummaryMatchApiContractShape() throws Exception {
        try (var api = new FakeDashboardApi()) {
            List<Sensor> sensors = api.sensors().get(5, TimeUnit.SECONDS);
            assertEquals(5, sensors.size());
            Sensor s = api.sensor("S-001").get(5, TimeUnit.SECONDS);
            assertEquals(-25.0, s.threshold().minTemp());
            assertEquals(-15.0, s.threshold().maxTemp());
            assertThrows(Exception.class, () -> api.sensor("NOPE").get(5, TimeUnit.SECONDS));
            Page<Alert> page = api.alerts("ACTIVE", null, null, null, null, 1, 50).get(5, TimeUnit.SECONDS);
            assertTrue(page.total() >= 1);
            assertFalse(page.items().isEmpty());
            Page<Alert> both = api.alerts("ACTIVE,ACKNOWLEDGED", null, null, null, null, 1, 50).get(5, TimeUnit.SECONDS);
            assertFalse(both.items().isEmpty(), "lọc nhiều status phải hoạt động");
            var sum = api.summary().get(5, TimeUnit.SECONDS);
            assertEquals(5, sum.sensorsTotal());
            assertEquals(sum.sensorsOnline() + sum.sensorsOffline(), 5);
            ReadingHistory hist = api.readings("S-001", Instant.now().minusSeconds(600),
                Instant.now(), "1m").get(5, TimeUnit.SECONDS);
            assertFalse(hist.points().isEmpty());
            assertEquals("1m", hist.interval());
        }
    }

    @Test
    void acknowledgeAndThresholdValidation() throws Exception {
        try (var api = new FakeDashboardApi()) {
            var before = api.alerts("ACTIVE", null, null, null, null, 1, 50).get(5, TimeUnit.SECONDS).items().get(0);
            Alert acked = api.acknowledge(before.id()).get(5, TimeUnit.SECONDS);
            assertTrue(acked.status() == Alert.Status.ACKNOWLEDGED || acked.status() == Alert.Status.RESOLVED);
            assertThrows(Exception.class, () -> api.updateThreshold("S-001",
                new UpdateThresholdRequest(-10, -20, 2, 0.5)).get(5, TimeUnit.SECONDS));
            var ok = api.updateThreshold("S-001",
                new UpdateThresholdRequest(-22, -16, 3, 0.5)).get(5, TimeUnit.SECONDS);
            assertEquals(-22.0, ok.minTemp());
            assertEquals(3, ok.breachCount());
        }
    }

    @Test
    void closeStopsRealtimeScheduler() throws Exception {
        var api = new FakeDashboardApi();
        CountDownLatch latch = new CountDownLatch(1);
        api.setOnReadingNew(ev -> latch.countDown());
        api.startRealtime();
        assertTrue(latch.await(10, TimeUnit.SECONDS));
        api.close();
        CountDownLatch afterClose = new CountDownLatch(1);
        api.setOnReadingNew(ev -> afterClose.countDown());
        assertFalse(afterClose.await(4, TimeUnit.SECONDS), "scheduler không được chạy sau khi close()");
    }
}
