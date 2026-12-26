package com.coldstorage.server.api;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Định tuyến và xử lý các endpoint REST /api/v1 (docs/API.md mục 3). Không đụng tới socket. */
final class RestController {

    static final String BASE = "/api/v1";
    private static final int MAX_POINTS = 2000;
    private static final Set<String> INTERVALS = Set.of("raw", "1m", "5m", "1h");
    private static final Set<String> ALERT_STATUSES = Set.of("ACTIVE", "ACKNOWLEDGED", "RESOLVED");
    private static final Set<String> ALERT_TYPES = Set.of("HIGH_TEMP", "LOW_TEMP", "SENSOR_OFFLINE", "DATA_ANOMALY");
    private static final BigDecimal TEMP_LIMIT = new BigDecimal("1000");
    private static final BigDecimal HYSTERESIS_MAX = new BigDecimal("99.9");

    static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /** Kết quả xử lý: mã HTTP + object JSON (có thể null cho 204). */
    record Result(int status, Object body) { }

    private final ApiRepository repo;
    private final JwtCodec jwt;
    private final PasswordVerifier passwords;
    private final EventPublisher events;
    private final Clock clock;
    private final Instant startedAt;
    private volatile Consumer<String> thresholdListener = id -> { };

    RestController(ApiRepository repo, JwtCodec jwt, PasswordVerifier passwords, EventPublisher events,
                   Clock clock) {
        this.repo = repo;
        this.jwt = jwt;
        this.passwords = passwords;
        this.events = events;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    void onThresholdChanged(Consumer<String> listener) {
        this.thresholdListener = listener == null ? id -> { } : listener;
    }

    Result handle(HttpRequest req) throws SQLException {
        String path = req.path();
        if (!path.startsWith(BASE + "/") && !path.equals(BASE)) {
            throw ApiException.notFound("Không có đường dẫn " + path);
        }
        String rest = path.substring(BASE.length());
        if (rest.length() > 1 && rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1);
        }
        String[] seg = rest.isEmpty() ? new String[0] : rest.substring(1).split("/", -1);
        String m = req.method();

        // --- công khai ---
        if (seg.length == 1 && seg[0].equals("health")) {
            requireMethod(m, "GET");
            return health();
        }
        if (seg.length == 2 && seg[0].equals("auth") && seg[1].equals("login")) {
            requireMethod(m, "POST");
            return login(req);
        }

        // --- cần đăng nhập ---
        AuthUser user = authenticate(req);
        if (seg.length == 2 && seg[0].equals("auth") && seg[1].equals("me")) {
            requireMethod(m, "GET");
            return new Result(200, userJson(user));
        }
        if (seg.length == 2 && seg[0].equals("dashboard") && seg[1].equals("summary")) {
            requireMethod(m, "GET");
            return new Result(200, repo.summary(clock.instant()));
        }
        if (seg.length >= 1 && seg[0].equals("sensors")) {
            return sensors(req, user, seg);
        }
        if (seg.length >= 1 && seg[0].equals("alerts")) {
            return alerts(req, user, seg);
        }
        throw ApiException.notFound("Không có đường dẫn " + path);
    }

    // ---------- auth ----------

    private Result login(HttpRequest req) throws SQLException {
        JsonNode body = body(req);
        String username = text(body, "username");
        String password = text(body, "password");
        Optional<ApiRepository.UserRow> row = repo.findUser(username);
        // luôn gọi verifier một lần để thời gian phản hồi ít phụ thuộc username có tồn tại không
        boolean ok = passwords.matches(password, row.map(ApiRepository.UserRow::passwordHash).orElse("$2a$10$invalid"));
        if (row.isEmpty() || !ok) {
            throw ApiException.unauthorized("Sai tên đăng nhập hoặc mật khẩu");
        }
        ApiRepository.UserRow u = row.get();
        AuthUser user = new AuthUser(u.id(), u.username(), u.role());
        Instant exp = jwt.expiryFromNow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", jwt.issue(user, exp));
        out.put("expiresAt", exp.toString());
        out.put("user", userJson(user));
        return new Result(200, out);
    }

    private AuthUser authenticate(HttpRequest req) {
        String h = req.header("authorization");
        if (h == null || !h.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw ApiException.unauthorized("Thiếu token");
        }
        return jwt.verify(h.substring(7).trim())
                .orElseThrow(() -> ApiException.unauthorized("Token sai hoặc đã hết hạn"));
    }

    private static Map<String, Object> userJson(AuthUser u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("username", u.username());
        m.put("role", u.role());
        return m;
    }

    // ---------- sensors ----------

    private Result sensors(HttpRequest req, AuthUser user, String[] seg) throws SQLException {
        String m = req.method();
        if (seg.length == 1) {
            requireMethod(m, "GET");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("items", repo.listSensors());
            return new Result(200, out);
        }
        String id = seg[1];
        if (seg.length == 2) {
            requireMethod(m, "GET");
            return new Result(200, repo.findSensor(id).orElseThrow(() -> sensorNotFound(id)));
        }
        if (seg.length == 3 && seg[2].equals("readings")) {
            requireMethod(m, "GET");
            return readings(req, id);
        }
        if (seg.length == 3 && seg[2].equals("threshold")) {
            if (m.equals("GET")) {
                return new Result(200, repo.findThreshold(id).orElseThrow(() -> sensorNotFound(id)));
            }
            requireMethod(m, "PUT");
            requireAdmin(user);
            return updateThreshold(req, id, user);
        }
        throw ApiException.notFound("Không có đường dẫn " + req.path());
    }

    private Result readings(HttpRequest req, String sensorId) throws SQLException {
        repo.findSensor(sensorId).orElseThrow(() -> sensorNotFound(sensorId));
        String interval = req.query("interval") == null ? "raw" : req.query("interval");
        if (!INTERVALS.contains(interval)) {
            throw ApiException.validation("interval phải là raw, 1m, 5m hoặc 1h");
        }
        Instant now = clock.instant();
        Instant to = instant(req.query("to"), "to", now);
        Instant from = instant(req.query("from"), "from", to.minus(Duration.ofHours(1)));
        if (!from.isBefore(to)) {
            throw ApiException.validation("from phải nhỏ hơn to");
        }
        List<Map<String, Object>> points = repo.readings(sensorId, from, to, interval, MAX_POINTS);
        if (points.size() > MAX_POINTS) {
            throw ApiException.validation("Kết quả vượt " + MAX_POINTS
                    + " điểm, hãy thu hẹp khoảng thời gian hoặc dùng interval lớn hơn (1m, 5m, 1h)");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sensorId", sensorId);
        out.put("interval", interval);
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("points", points);
        return new Result(200, out);
    }

    private Result updateThreshold(HttpRequest req, String sensorId, AuthUser user) throws SQLException {
        JsonNode body = body(req);
        Map<String, Object> current = repo.findThreshold(sensorId).orElseThrow(() -> sensorNotFound(sensorId));
        BigDecimal min = decimal(body, "minTemp", true, null);
        BigDecimal max = decimal(body, "maxTemp", true, null);
        BigDecimal hyst = decimal(body, "hysteresis", false, (BigDecimal) current.get("hysteresis"));
        int breach;
        if (body.has("breachCount") && !body.get("breachCount").isNull()) {
            JsonNode b = body.get("breachCount");
            if (!b.isIntegralNumber() || !b.canConvertToInt()) {
                throw ApiException.validation("breachCount phải là số nguyên");
            }
            breach = b.asInt();
        } else {
            breach = (Integer) current.get("breachCount");
        }
        if (min.abs().compareTo(TEMP_LIMIT) >= 0 || max.abs().compareTo(TEMP_LIMIT) >= 0) {
            throw ApiException.validation("minTemp/maxTemp phải nằm trong (-1000, 1000)");
        }
        if (min.compareTo(max) >= 0) {
            throw ApiException.validation("minTemp phải nhỏ hơn maxTemp");
        }
        if (breach < 1 || breach > 10) {
            throw ApiException.validation("breachCount phải từ 1 đến 10");
        }
        if (hyst.signum() < 0 || hyst.compareTo(HYSTERESIS_MAX) > 0) {
            throw ApiException.validation("hysteresis phải từ 0 đến 99.9");
        }
        Map<String, Object> updated = repo.updateThreshold(sensorId, min, max, breach, hyst, user.id());
        try {
            thresholdListener.accept(sensorId);
        } catch (RuntimeException e) {
            // listener của phần khác không được làm hỏng response; log do ApiServer lo
            ApiServer.LOG.warn("thresholdListener lỗi cho {}", sensorId, e);
        }
        return new Result(200, updated);
    }

    // ---------- alerts ----------

    private Result alerts(HttpRequest req, AuthUser user, String[] seg) throws SQLException {
        String m = req.method();
        if (seg.length == 1) {
            requireMethod(m, "GET");
            return listAlerts(req);
        }
        long id = alertId(seg[1]);
        if (seg.length == 2) {
            requireMethod(m, "GET");
            return new Result(200, repo.findAlert(id).orElseThrow(() -> alertNotFound(id)));
        }
        if (seg.length == 3 && seg[2].equals("ack")) {
            requireMethod(m, "POST");
            requireAdmin(user);
            Map<String, Object> updated = repo.acknowledge(id, user.id());
            events.publish("alert.updated", updated);
            return new Result(200, updated);
        }
        throw ApiException.notFound("Không có đường dẫn " + req.path());
    }

    private Result listAlerts(HttpRequest req) throws SQLException {
        List<String> statuses = new ArrayList<>();
        String st = req.query("status");
        if (st != null && !st.isBlank()) {
            for (String s : st.split(",")) {
                String v = s.trim().toUpperCase(java.util.Locale.ROOT);
                if (!ALERT_STATUSES.contains(v)) {
                    throw ApiException.validation("status không hợp lệ: " + s.trim());
                }
                statuses.add(v);
            }
        }
        String type = req.query("type");
        if (type != null && !type.isBlank()) {
            type = type.trim().toUpperCase(java.util.Locale.ROOT);
            if (!ALERT_TYPES.contains(type)) {
                throw ApiException.validation("type không hợp lệ");
            }
        } else {
            type = null;
        }
        String sensorId = req.query("sensorId");
        if (sensorId != null && sensorId.isBlank()) {
            sensorId = null;
        }
        Instant from = req.query("from") == null ? null : instant(req.query("from"), "from", null);
        Instant to = req.query("to") == null ? null : instant(req.query("to"), "to", null);
        int page = intParam(req.query("page"), "page", 1, 1, Integer.MAX_VALUE / 200);
        int size = intParam(req.query("size"), "size", 50, 1, 200);
        return new Result(200, repo.listAlerts(new ApiRepository.AlertFilter(statuses, type, sensorId, from, to),
                page, size));
    }

    // ---------- health ----------

    private Result health() {
        int online = repo.onlineSensorsOrMinusOne();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", online >= 0 ? "UP" : "DEGRADED");
        m.put("db", online >= 0 ? "UP" : "DOWN");
        m.put("connectedSensors", Math.max(online, 0));
        m.put("uptimeSec", Duration.between(startedAt, clock.instant()).toSeconds());
        return new Result(200, m);
    }

    // ---------- helpers ----------

    private static void requireMethod(String actual, String expected) {
        if (!actual.equals(expected)) {
            throw new ApiException(405, "METHOD_NOT_ALLOWED", "Phương thức " + actual + " không được hỗ trợ");
        }
    }

    private static void requireAdmin(AuthUser user) {
        if (!user.isAdmin()) {
            throw ApiException.forbidden("Chỉ ADMIN được thực hiện thao tác này");
        }
    }

    private static ApiException sensorNotFound(String id) {
        return ApiException.notFound("Không tìm thấy sensor " + id);
    }

    private static ApiException alertNotFound(long id) {
        return ApiException.notFound("Không tìm thấy cảnh báo " + id);
    }

    private static long alertId(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw ApiException.validation("id cảnh báo phải là số nguyên");
        }
    }

    private static JsonNode body(HttpRequest req) {
        if (req.body().length == 0) {
            throw ApiException.validation("Thiếu body JSON");
        }
        try {
            JsonNode n = MAPPER.readTree(req.body());
            if (n == null || !n.isObject()) {
                throw ApiException.validation("Body phải là một JSON object");
            }
            return n;
        } catch (IOException e) {
            throw ApiException.validation("Body không phải JSON hợp lệ");
        }
    }

    private static String text(JsonNode body, String field) {
        JsonNode n = body.get(field);
        if (n == null || !n.isTextual() || n.asText().isEmpty()) {
            throw ApiException.validation(field + " là bắt buộc");
        }
        return n.asText();
    }

    private static BigDecimal decimal(JsonNode body, String field, boolean required, BigDecimal fallback) {
        JsonNode n = body.get(field);
        if (n == null || n.isNull()) {
            if (required) {
                throw ApiException.validation(field + " là bắt buộc");
            }
            return fallback;
        }
        if (!n.isNumber()) {
            throw ApiException.validation(field + " phải là số");
        }
        return n.decimalValue();
    }

    private static Instant instant(String raw, String name, Instant fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw ApiException.validation(name + " phải là thời gian ISO-8601 UTC, ví dụ 2026-12-21T08:30:00Z");
        }
    }

    private static int intParam(String raw, String name, int def, int min, int max) {
        if (raw == null || raw.isBlank()) {
            return def;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < min || v > max) {
                throw ApiException.validation(name + " phải từ " + min + " đến " + max);
            }
            return v;
        } catch (NumberFormatException e) {
            throw ApiException.validation(name + " phải là số nguyên");
        }
    }
}
