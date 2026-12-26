package com.coldstorage.server.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.coldstorage.server.auth.AuthService;
import com.coldstorage.server.auth.PasswordHasher;
import com.coldstorage.server.repository.JdbcUserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Kiểm thử REST + WebSocket trên PostgreSQL thật (đã chạy Flyway V1, V2).
 * Lớp con cung cấp DataSource (Testcontainers trong CI).
 */
abstract class ApiIntegrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    protected ApiServer api;
    private DataSource ds;
    private String base;
    private final AtomicInteger thresholdChanges = new AtomicInteger();
    private volatile String lastThresholdSensor;

    /** DataSource tới DB đã migrate (5 sensor seed S-001..S-005). */
    protected abstract DataSource dataSource() throws Exception;

    @BeforeEach
    void start() throws Exception {
        ds = dataSource();
        PasswordHasher hasher = new PasswordHasher();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM alerts");
            st.execute("DELETE FROM readings");
            st.execute("DELETE FROM users");
            st.execute("ALTER SEQUENCE alerts_id_seq RESTART WITH 1");
            st.execute("ALTER SEQUENCE users_id_seq RESTART WITH 1");
            st.execute("UPDATE sensors SET status = 'OFFLINE', last_seen_at = NULL");
            st.execute("DELETE FROM thresholds");
            st.execute("INSERT INTO thresholds (sensor_id, min_temp, max_temp) VALUES "
                    + "('S-001',-25,-15),('S-002',-25,-15),('S-003',-25,-15),('S-004',0,8),('S-005',0,8)");
            st.execute("INSERT INTO users (username, password_hash, role) VALUES "
                    + "('admin', '" + hasher.hash("admin123") + "', 'ADMIN'), "
                    + "('viewer', '" + hasher.hash("viewer123") + "', 'VIEWER')");
        }
        AuthService auth = new AuthService(new JdbcUserRepository(ds), hasher,
                "test-secret-test-secret-1234567890", Clock.systemUTC());
        api = new ApiServer(new ApiConfig(0, "127.0.0.1"), ds, auth, Clock.systemUTC());
        api.onThresholdChanged(id -> {
            thresholdChanges.incrementAndGet();
            lastThresholdSensor = id;
        });
        api.start();
        base = "http://127.0.0.1:" + api.port();
    }

    @AfterEach
    void stop() {
        api.close();
    }

    // ---------- helpers ----------

    private record Resp(int status, JsonNode body, HttpResponse<String> raw) { }

    private Resp call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode n = r.body().isEmpty() ? null : JSON.readTree(r.body());
        return new Resp(r.statusCode(), n, r);
    }

    private String login(String user, String pass) throws Exception {
        Resp r = call("POST", "/api/v1/auth/login", null,
                "{\"username\":\"" + user + "\",\"password\":\"" + pass + "\"}");
        assertEquals(200, r.status(), r.raw().body());
        return r.body().get("token").asText();
    }

    private String admin() throws Exception {
        return login("admin", "admin123");
    }

    private String viewer() throws Exception {
        return login("viewer", "viewer123");
    }

    private void sql(String statement) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    private void assertError(Resp r, int status, String code) {
        assertEquals(status, r.status(), String.valueOf(r.body()));
        assertEquals(code, r.body().path("error").path("code").asText());
        assertFalse(r.body().path("error").path("message").asText().isEmpty());
    }

    // ---------- health / auth ----------

    @Test
    void healthIsPublic() throws Exception {
        Resp r = call("GET", "/api/v1/health", null, null);
        assertEquals(200, r.status());
        assertEquals("UP", r.body().get("status").asText());
        assertEquals("UP", r.body().get("db").asText());
        assertEquals(0, r.body().get("connectedSensors").asInt());
        assertTrue(r.body().get("uptimeSec").asLong() >= 0);
        sql("UPDATE sensors SET status = 'ONLINE' WHERE id IN ('S-001','S-002')");
        assertEquals(2, call("GET", "/api/v1/health", null, null).body().get("connectedSensors").asInt());
    }

    @Test
    void loginSuccessAndMe() throws Exception {
        Resp r = call("POST", "/api/v1/auth/login", null, "{\"username\":\"admin\",\"password\":\"admin123\"}");
        assertEquals(200, r.status());
        assertEquals("ADMIN", r.body().at("/user/role").asText());
        assertEquals("admin", r.body().at("/user/username").asText());
        assertTrue(r.body().get("expiresAt").asText().endsWith("Z"));
        Resp me = call("GET", "/api/v1/auth/me", r.body().get("token").asText(), null);
        assertEquals(200, me.status());
        assertEquals("admin", me.body().get("username").asText());
        assertEquals(1, me.body().get("id").asInt());
    }

    @Test
    void loginFailures() throws Exception {
        assertError(call("POST", "/api/v1/auth/login", null, "{\"username\":\"admin\",\"password\":\"bad\"}"),
                401, "UNAUTHORIZED");
        assertError(call("POST", "/api/v1/auth/login", null, "{\"username\":\"nobody\",\"password\":\"x\"}"),
                401, "UNAUTHORIZED");
        assertError(call("POST", "/api/v1/auth/login", null, "{\"username\":\"admin\"}"), 400, "VALIDATION_ERROR");
        assertError(call("POST", "/api/v1/auth/login", null, "not json"), 400, "VALIDATION_ERROR");
        assertError(call("POST", "/api/v1/auth/login", null, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/auth/login", null, null), 405, "METHOD_NOT_ALLOWED");
    }

    @Test
    void protectedEndpointsNeedValidToken() throws Exception {
        assertError(call("GET", "/api/v1/sensors", null, null), 401, "UNAUTHORIZED");
        assertError(call("GET", "/api/v1/sensors", "garbage", null), 401, "UNAUTHORIZED");
        String t = admin();
        String tampered = t.substring(0, t.length() - 2) + (t.endsWith("AA") ? "BB" : "AA");
        assertError(call("GET", "/api/v1/sensors", tampered, null), 401, "UNAUTHORIZED");
        assertError(call("GET", "/api/v1/unknown", t, null), 404, "NOT_FOUND");
        assertError(call("GET", "/other", null, null), 404, "NOT_FOUND");
    }

    // ---------- sensors ----------

    @Test
    void sensorsListWithLatestReadingThresholdAndAlertCount() throws Exception {
        sql("INSERT INTO readings (sensor_id, temperature, humidity, door_open, measured_at) VALUES "
                + "('S-001', -19.00, 60.0, false, '2026-12-21T08:00:00Z'),"
                + "('S-001', -18.40, 62.5, true, '2026-12-21T08:30:00Z')");
        sql("INSERT INTO alerts (sensor_id, type, severity, status, message) VALUES "
                + "('S-001', 'HIGH_TEMP', 'WARNING', 'ACTIVE', 'm'),"
                + "('S-001', 'DATA_ANOMALY', 'INFO', 'RESOLVED', 'old')");
        Resp r = call("GET", "/api/v1/sensors", admin(), null);
        assertEquals(200, r.status());
        JsonNode items = r.body().get("items");
        assertEquals(5, items.size());
        JsonNode s1 = items.get(0);
        assertEquals("S-001", s1.get("id").asText());
        assertEquals("OFFLINE", s1.get("status").asText());
        assertTrue(s1.get("enabled").asBoolean());
        assertEquals(-18.40, s1.at("/latestReading/temperature").asDouble(), 0.0001);
        assertEquals(62.5, s1.at("/latestReading/humidity").asDouble(), 0.0001);
        assertTrue(s1.at("/latestReading/doorOpen").asBoolean());
        assertEquals("2026-12-21T08:30:00Z", s1.at("/latestReading/measuredAt").asText());
        assertEquals(-25.0, s1.at("/threshold/minTemp").asDouble(), 0.0001);
        assertEquals(2, s1.at("/threshold/breachCount").asInt());
        assertEquals(1, s1.get("activeAlertCount").asInt());
        assertTrue(s1.get("lastSeenAt").isNull());
        JsonNode s2 = items.get(1);
        assertTrue(s2.get("latestReading").isNull(), "chưa có số đo thì latestReading = null");
        assertEquals(0, s2.get("activeAlertCount").asInt());
        assertFalse(s1.has("authToken") || s1.has("auth_token"), "token sensor không được lộ qua API");
        assertFalse(r.raw().body().contains("demo-token"));
    }

    @Test
    void sensorDetailAndNotFound() throws Exception {
        String t = viewer();
        Resp r = call("GET", "/api/v1/sensors/S-004", t, null);
        assertEquals(200, r.status());
        assertEquals("S-004", r.body().get("id").asText());
        assertEquals(8.0, r.body().at("/threshold/maxTemp").asDouble(), 0.0001);
        assertError(call("GET", "/api/v1/sensors/S-999", t, null), 404, "NOT_FOUND");
    }

    @Test
    void readingsRawAndAggregated() throws Exception {
        sql("INSERT INTO readings (sensor_id, temperature, humidity, measured_at) VALUES "
                + "('S-001', -20.00, 60, '2026-12-21T07:30:10Z'),"
                + "('S-001', -18.00, 62, '2026-12-21T07:32:00Z'),"
                + "('S-001', -16.00, 64, '2026-12-21T07:36:00Z'),"
                + "('S-001', -10.00, 70, '2026-12-21T08:30:00Z')");
        String t = viewer();
        String q = "/api/v1/sensors/S-001/readings?from=2026-12-21T07:30:00Z&to=2026-12-21T08:30:00Z";
        Resp raw = call("GET", q, t, null);
        assertEquals(200, raw.status(), String.valueOf(raw.body()));
        assertEquals("raw", raw.body().get("interval").asText());
        assertEquals(3, raw.body().get("points").size(), "khoảng nửa mở [from,to): bỏ 08:30:00");
        JsonNode p0 = raw.body().at("/points/0");
        assertEquals("2026-12-21T07:30:10Z", p0.get("ts").asText());
        assertEquals(p0.get("temperature").asDouble(), p0.get("minTemp").asDouble(), 0.0001);
        assertEquals(p0.get("temperature").asDouble(), p0.get("maxTemp").asDouble(), 0.0001);
        assertEquals(1, p0.get("count").asInt());

        Resp m5 = call("GET", q + "&interval=5m", t, null);
        assertEquals(200, m5.status());
        JsonNode pts = m5.body().get("points");
        assertEquals(2, pts.size());
        assertEquals("2026-12-21T07:30:00Z", pts.get(0).get("ts").asText());
        assertEquals(-19.0, pts.get(0).get("temperature").asDouble(), 0.0001);
        assertEquals(-20.0, pts.get(0).get("minTemp").asDouble(), 0.0001);
        assertEquals(-18.0, pts.get(0).get("maxTemp").asDouble(), 0.0001);
        assertEquals(61.0, pts.get(0).get("humidity").asDouble(), 0.0001);
        assertEquals(2, pts.get(0).get("count").asInt());
        assertEquals("2026-12-21T07:35:00Z", pts.get(1).get("ts").asText());
        assertEquals("5m", m5.body().get("interval").asText());

        assertEquals(1, call("GET", q + "&interval=1h", t, null).body().get("points").size());
        assertEquals(3, call("GET", q + "&interval=1m", t, null).body().get("points").size());
    }

    @Test
    void readingsDefaultsAndValidation() throws Exception {
        String t = viewer();
        Resp r = call("GET", "/api/v1/sensors/S-001/readings", t, null);
        assertEquals(200, r.status());
        assertEquals(0, r.body().get("points").size());
        assertTrue(r.body().get("from").asText().compareTo(r.body().get("to").asText()) < 0);
        String p = "/api/v1/sensors/S-001/readings";
        assertError(call("GET", p + "?interval=2m", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", p + "?from=yesterday", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", p + "?from=2026-12-21T08:30:00Z&to=2026-12-21T08:30:00Z", t, null),
                400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/sensors/S-999/readings", t, null), 404, "NOT_FOUND");
    }

    @Test
    void readingsOver2000PointsRejectedButAggregationWorks() throws Exception {
        sql("INSERT INTO readings (sensor_id, temperature, measured_at) "
                + "SELECT 'S-002', -20, TIMESTAMPTZ '2026-12-21T00:00:00Z' + (g || ' seconds')::interval "
                + "FROM generate_series(0, 2500) g");
        String q = "/api/v1/sensors/S-002/readings?from=2026-12-21T00:00:00Z&to=2026-12-21T02:00:00Z";
        String t = admin();
        Resp raw = call("GET", q, t, null);
        assertError(raw, 400, "VALIDATION_ERROR");
        assertTrue(raw.body().at("/error/message").asText().contains("interval"));
        Resp m1 = call("GET", q + "&interval=1m", t, null);
        assertEquals(200, m1.status());
        assertEquals(42, m1.body().get("points").size());
        // đúng 2000 điểm thì được chấp nhận
        Resp ok = call("GET", "/api/v1/sensors/S-002/readings?from=2026-12-21T00:00:00Z&to=2026-12-21T00:33:20Z", t, null);
        assertEquals(200, ok.status());
        assertEquals(2000, ok.body().get("points").size());
    }

    // ---------- thresholds ----------

    @Test
    void thresholdGetAndAdminUpdate() throws Exception {
        String t = admin();
        Resp g = call("GET", "/api/v1/sensors/S-001/threshold", viewer(), null);
        assertEquals(200, g.status());
        assertEquals("S-001", g.body().get("sensorId").asText());
        assertEquals(0.5, g.body().get("hysteresis").asDouble(), 0.0001);
        assertTrue(g.body().get("updatedAt").asText().endsWith("Z"));

        Resp u = call("PUT", "/api/v1/sensors/S-001/threshold", t,
                "{\"minTemp\":-22.0,\"maxTemp\":-16.0,\"breachCount\":3,\"hysteresis\":0.8}");
        assertEquals(200, u.status(), String.valueOf(u.body()));
        assertEquals(-22.0, u.body().get("minTemp").asDouble(), 0.0001);
        assertEquals(3, u.body().get("breachCount").asInt());
        assertEquals(0.8, u.body().get("hysteresis").asDouble(), 0.0001);
        assertEquals(1, thresholdChanges.get());
        assertEquals("S-001", lastThresholdSensor);
        Resp after = call("GET", "/api/v1/sensors/S-001", t, null);
        assertEquals(-16.0, after.body().at("/threshold/maxTemp").asDouble(), 0.0001);
        try (Connection c = ds.getConnection(); Statement st = c.createStatement();
             var rs = st.executeQuery("SELECT updated_by FROM thresholds WHERE sensor_id = 'S-001'")) {
            rs.next();
            assertEquals(1, rs.getLong(1), "updated_by ghi lại admin");
        }
        // breachCount/hysteresis không gửi thì giữ nguyên
        Resp part = call("PUT", "/api/v1/sensors/S-001/threshold", t, "{\"minTemp\":-23,\"maxTemp\":-14}");
        assertEquals(200, part.status());
        assertEquals(3, part.body().get("breachCount").asInt());
    }

    @Test
    void thresholdUpdateRules() throws Exception {
        String p = "/api/v1/sensors/S-001/threshold";
        assertError(call("PUT", p, viewer(), "{\"minTemp\":-22,\"maxTemp\":-16}"), 403, "FORBIDDEN");
        assertError(call("PUT", p, null, "{\"minTemp\":-22,\"maxTemp\":-16}"), 401, "UNAUTHORIZED");
        String t = admin();
        assertError(call("PUT", p, t, "{\"minTemp\":-10,\"maxTemp\":-10}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-5,\"maxTemp\":-10}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-22,\"maxTemp\":-16,\"breachCount\":11}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-22,\"maxTemp\":-16,\"breachCount\":0}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-22,\"maxTemp\":-16,\"breachCount\":2.5}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-22,\"maxTemp\":-16,\"hysteresis\":-1}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-22,\"maxTemp\":-16,\"hysteresis\":100}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":\"-22\",\"maxTemp\":-16}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"maxTemp\":-16}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", p, t, "{\"minTemp\":-5000,\"maxTemp\":-16}"), 400, "VALIDATION_ERROR");
        assertError(call("PUT", "/api/v1/sensors/S-999/threshold", t, "{\"minTemp\":-22,\"maxTemp\":-16}"),
                404, "NOT_FOUND");
        assertEquals(0, thresholdChanges.get(), "request lỗi không được kích hoạt listener");
        // dữ liệu không đổi
        assertEquals(-25.0, call("GET", p, t, null).body().get("minTemp").asDouble(), 0.0001);
    }

    // ---------- alerts ----------

    private void seedAlerts() throws Exception {
        sql("INSERT INTO alerts (sensor_id, type, severity, status, message, value, threshold, raised_at) VALUES "
                + "('S-001','HIGH_TEMP','WARNING','ACTIVE','a1',-12.5,-15.0,'2026-12-21T08:00:00Z'),"
                + "('S-002','LOW_TEMP','CRITICAL','ACTIVE','a2',-30,-25,'2026-12-21T08:10:00Z'),"
                + "('S-003','SENSOR_OFFLINE','CRITICAL','ACKNOWLEDGED','a3',NULL,NULL,'2026-12-21T08:20:00Z'),"
                + "('S-001','DATA_ANOMALY','INFO','ACTIVE','a4',NULL,NULL,'2026-12-21T08:30:00Z'),"
                + "('S-002','HIGH_TEMP','WARNING','RESOLVED','a5',-14,-15,'2026-12-21T07:00:00Z')");
    }

    @Test
    void alertsListFiltersAndPagination() throws Exception {
        seedAlerts();
        String t = viewer();
        Resp all = call("GET", "/api/v1/alerts", t, null);
        assertEquals(200, all.status());
        assertEquals(5, all.body().get("total").asInt());
        assertEquals(1, all.body().get("page").asInt());
        assertEquals(50, all.body().get("size").asInt());
        assertEquals("a4", all.body().at("/items/0/message").asText(), "mới nhất trước");
        assertEquals("a5", all.body().at("/items/4/message").asText());
        JsonNode first = all.body().at("/items/0");
        for (String f : List.of("id", "sensorId", "type", "severity", "status", "message", "reason", "value",
                "threshold", "raisedAt", "acknowledgedAt", "acknowledgedBy", "resolvedAt")) {
            assertTrue(first.has(f), "thiếu trường " + f);
        }
        assertEquals(4, call("GET", "/api/v1/alerts?status=ACTIVE,ACKNOWLEDGED", t, null).body().get("total").asInt());
        assertEquals(1, call("GET", "/api/v1/alerts?status=RESOLVED", t, null).body().get("total").asInt());
        assertEquals(2, call("GET", "/api/v1/alerts?sensorId=S-001", t, null).body().get("total").asInt());
        assertEquals(1, call("GET", "/api/v1/alerts?type=SENSOR_OFFLINE", t, null).body().get("total").asInt());
        assertEquals(2, call("GET", "/api/v1/alerts?from=2026-12-21T08:10:00Z&to=2026-12-21T08:30:00Z", t, null)
                .body().get("total").asInt());
        Resp p2 = call("GET", "/api/v1/alerts?page=2&size=2", t, null);
        assertEquals(2, p2.body().get("items").size());
        assertEquals(5, p2.body().get("total").asInt());
        assertEquals("a2", p2.body().at("/items/0/message").asText());
        assertEquals("a1", p2.body().at("/items/1/message").asText());
        assertEquals(0, call("GET", "/api/v1/alerts?page=9&size=2", t, null).body().get("items").size());
        assertError(call("GET", "/api/v1/alerts?status=BOGUS", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/alerts?type=BOGUS", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/alerts?size=201", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/alerts?page=0", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/alerts?size=abc", t, null), 400, "VALIDATION_ERROR");
        assertError(call("GET", "/api/v1/alerts?from=nope", t, null), 400, "VALIDATION_ERROR");
    }

    @Test
    void alertDetail() throws Exception {
        seedAlerts();
        String t = viewer();
        Resp r = call("GET", "/api/v1/alerts/1", t, null);
        assertEquals(200, r.status());
        assertEquals("a1", r.body().get("message").asText());
        assertEquals(-12.5, r.body().get("value").asDouble(), 0.0001);
        assertEquals("2026-12-21T08:00:00Z", r.body().get("raisedAt").asText());
        assertTrue(r.body().get("acknowledgedBy").isNull());
        assertError(call("GET", "/api/v1/alerts/999", t, null), 404, "NOT_FOUND");
        assertError(call("GET", "/api/v1/alerts/abc", t, null), 400, "VALIDATION_ERROR");
    }

    @Test
    void ackLifecycleAndPermissions() throws Exception {
        seedAlerts();
        String t = admin();
        assertError(call("POST", "/api/v1/alerts/1/ack", viewer(), null), 403, "FORBIDDEN");
        assertError(call("GET", "/api/v1/alerts/1/ack", t, null), 405, "METHOD_NOT_ALLOWED");

        Resp a = call("POST", "/api/v1/alerts/1/ack", t, null);
        assertEquals(200, a.status(), String.valueOf(a.body()));
        assertEquals("ACKNOWLEDGED", a.body().get("status").asText());
        assertEquals("admin", a.body().get("acknowledgedBy").asText());
        assertNotNullText(a.body().get("acknowledgedAt"));
        assertTrue(a.body().get("resolvedAt").isNull());
        assertError(call("POST", "/api/v1/alerts/1/ack", t, null), 409, "CONFLICT");
        assertError(call("POST", "/api/v1/alerts/3/ack", t, null), 409, "CONFLICT"); // đã ACKNOWLEDGED
        assertError(call("POST", "/api/v1/alerts/5/ack", t, null), 409, "CONFLICT"); // đã RESOLVED
        assertError(call("POST", "/api/v1/alerts/999/ack", t, null), 404, "NOT_FOUND");

        Resp an = call("POST", "/api/v1/alerts/4/ack", t, null); // DATA_ANOMALY: ACTIVE -> RESOLVED
        assertEquals("RESOLVED", an.body().get("status").asText());
        assertNotNullText(an.body().get("resolvedAt"));
        assertNotNullText(an.body().get("acknowledgedAt"));
    }

    private static void assertNotNullText(JsonNode n) {
        assertNotNull(n);
        assertFalse(n.isNull());
        assertTrue(n.asText().endsWith("Z"));
    }

    @Test
    void concurrentAckOnlyOneWins() throws Exception {
        seedAlerts();
        String t = admin();
        ExecutorService ex = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                fs.add(ex.submit(() -> call("POST", "/api/v1/alerts/2/ack", t, null).status()));
            }
            int ok = 0;
            int conflict = 0;
            for (Future<Integer> f : fs) {
                int s = f.get(10, TimeUnit.SECONDS);
                if (s == 200) {
                    ok++;
                } else if (s == 409) {
                    conflict++;
                }
            }
            assertEquals(1, ok);
            assertEquals(7, conflict);
        } finally {
            ex.shutdownNow();
        }
    }

    // ---------- summary ----------

    @Test
    void dashboardSummary() throws Exception {
        seedAlerts();
        sql("UPDATE sensors SET status = 'ONLINE' WHERE id IN ('S-001','S-002','S-003','S-004')");
        Resp r = call("GET", "/api/v1/dashboard/summary", viewer(), null);
        assertEquals(200, r.status());
        assertEquals(5, r.body().get("sensorsTotal").asInt());
        assertEquals(4, r.body().get("sensorsOnline").asInt());
        assertEquals(1, r.body().get("sensorsOffline").asInt());
        assertEquals(4, r.body().get("activeAlerts").asInt(), "status <> RESOLVED");
        assertEquals(2, r.body().get("criticalAlerts").asInt());
        assertTrue(r.body().get("updatedAt").asText().endsWith("Z"));
    }

    // ---------- HTTP-level ----------

    @Test
    void corsPreflightAndHeaders() throws Exception {
        // HttpClient chặn header Origin, nên dùng socket thô
        try (Socket s = new Socket("127.0.0.1", api.port())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(("OPTIONS /api/v1/sensors HTTP/1.1\r\nHost: x\r\n"
                    + "Origin: http://localhost:5173\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            String resp = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(resp.startsWith("HTTP/1.1 204"), resp);
            assertTrue(resp.contains("Access-Control-Allow-Origin: http://localhost:5173"), resp);
            assertTrue(resp.contains("Authorization"), resp);
        }
        try (Socket s = new Socket("127.0.0.1", api.port())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(("GET /api/v1/health HTTP/1.1\r\nHost: x\r\n"
                    + "Origin: http://evil.example.com\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            String resp = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(resp.startsWith("HTTP/1.1 200"), resp);
            assertFalse(resp.contains("Access-Control-Allow-Origin"), resp);
        }
    }

    @Test
    void malformedRequestGets400AndServerSurvives() throws Exception {
        try (Socket s = new Socket("127.0.0.1", api.port())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write("GARBAGE\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            String resp = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(resp.startsWith("HTTP/1.1 400"), resp);
            assertTrue(resp.contains("VALIDATION_ERROR"), resp);
        }
        try (Socket s = new Socket("127.0.0.1", api.port())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(("POST /api/v1/auth/login HTTP/1.1\r\nHost: x\r\nContent-Length: 999999\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            String resp = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(resp.startsWith("HTTP/1.1 413"), resp);
        }
        assertEquals(200, call("GET", "/api/v1/health", null, null).status());
    }

    @Test
    void manyParallelRequests() throws Exception {
        String t = viewer();
        ExecutorService ex = Executors.newFixedThreadPool(16);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                fs.add(ex.submit(() -> call("GET", "/api/v1/sensors", t, null).status()));
            }
            for (Future<Integer> f : fs) {
                assertEquals(200, f.get(20, TimeUnit.SECONDS));
            }
        } finally {
            ex.shutdownNow();
        }
    }

    // ---------- WebSocket ----------

    private static final class WsProbe implements WebSocket.Listener {
        final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<Integer> closes = new LinkedBlockingQueue<>();
        private final StringBuilder partial = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                messages.add(partial.toString());
                partial.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            closes.add(code);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            closes.add(-1);
        }
    }

    private WebSocket connect(String token, WsProbe probe) throws Exception {
        String url = "ws://127.0.0.1:" + api.port() + "/ws" + (token == null ? "" : "?token=" + token);
        return http.newWebSocketBuilder().buildAsync(URI.create(url), probe).get(5, TimeUnit.SECONDS);
    }

    @Test
    void webSocketReceivesPublishedEventsAndPong() throws Exception {
        WsProbe a = new WsProbe();
        WsProbe b = new WsProbe();
        WebSocket wa = connect(viewer(), a);
        WebSocket wb = connect(admin(), b);
        waitFor(() -> api.webSocketClients() == 2);

        api.events().publish("reading.new", Map.of("sensorId", "S-001", "temperature", -18.4, "humidity", 62.5,
                "doorOpen", false, "measuredAt", "2026-12-21T08:30:00Z"));
        for (WsProbe p : List.of(a, b)) {
            JsonNode m = JSON.readTree(p.messages.poll(5, TimeUnit.SECONDS));
            assertEquals("reading.new", m.get("event").asText());
            assertTrue(m.get("ts").asText().endsWith("Z"));
            assertEquals("S-001", m.at("/data/sensorId").asText());
            assertEquals(-18.4, m.at("/data/temperature").asDouble(), 0.0001);
        }

        wa.sendText("{\"action\":\"ping\"}", true).get(5, TimeUnit.SECONDS);
        JsonNode pong = JSON.readTree(a.messages.poll(5, TimeUnit.SECONDS));
        assertEquals("pong", pong.get("event").asText());
        assertTrue(pong.get("data").isObject());
        assertNull(b.messages.poll(300, TimeUnit.MILLISECONDS), "pong chỉ gửi cho client đã ping");

        wa.sendText("không phải json", true).get(5, TimeUnit.SECONDS); // bị bỏ qua, không đóng kết nối
        wa.sendText("{\"action\":\"ping\"}", true).get(5, TimeUnit.SECONDS);
        assertEquals("pong", JSON.readTree(a.messages.poll(5, TimeUnit.SECONDS)).get("event").asText());

        wa.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(5, TimeUnit.SECONDS);
        assertEquals(1000, a.closes.poll(5, TimeUnit.SECONDS));
        waitFor(() -> api.webSocketClients() == 1);
        wb.abort();
        waitFor(() -> api.webSocketClients() == 0);
    }

    @Test
    void webSocketRejectsBadTokenWith4401() throws Exception {
        for (String token : new String[] {null, "garbage", "a.b.c"}) {
            WsProbe p = new WsProbe();
            connect(token, p);
            assertEquals(4401, p.closes.poll(5, TimeUnit.SECONDS), "token=" + token);
        }
        assertEquals(0, api.webSocketClients());
    }

    @Test
    void ackPushesAlertUpdatedToWebSocket() throws Exception {
        seedAlerts();
        String t = admin();
        WsProbe p = new WsProbe();
        connect(viewer(), p);
        waitFor(() -> api.webSocketClients() == 1);
        assertEquals(200, call("POST", "/api/v1/alerts/1/ack", t, null).status());
        JsonNode m = JSON.readTree(p.messages.poll(5, TimeUnit.SECONDS));
        assertEquals("alert.updated", m.get("event").asText());
        assertEquals(1, m.at("/data/id").asInt());
        assertEquals("ACKNOWLEDGED", m.at("/data/status").asText());
        // alert.raised do Alert Engine phát: dùng repository để dựng payload
        api.events().publish("alert.raised", api.repository().findAlert(2).orElseThrow());
        JsonNode r = JSON.readTree(p.messages.poll(5, TimeUnit.SECONDS));
        assertEquals("alert.raised", r.get("event").asText());
        assertEquals("S-002", r.at("/data/sensorId").asText());
    }

    @Test
    void notAWebSocketUpgradeOnWsPath() throws Exception {
        Resp r = call("GET", "/ws", null, null);
        assertEquals(400, r.status());
    }

    @Test
    void slowOrManyClientsDoNotBlockPublish() throws Exception {
        List<WebSocket> sockets = new ArrayList<>();
        String t = viewer();
        for (int i = 0; i < 30; i++) {
            sockets.add(connect(t, new WsProbe()));
        }
        waitFor(() -> api.webSocketClients() == 30);
        long start = System.nanoTime();
        for (int i = 0; i < 500; i++) {
            api.events().publish("reading.new", Map.of("sensorId", "S-001", "n", i));
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ms < 2000, "publish phải không chặn, mất " + ms + "ms");
        sockets.forEach(WebSocket::abort);
        waitFor(() -> api.webSocketClients() == 0);
    }

    private static void waitFor(java.util.function.BooleanSupplier cond) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("điều kiện không đạt sau 5s");
            }
            Thread.sleep(20);
        }
    }
}
