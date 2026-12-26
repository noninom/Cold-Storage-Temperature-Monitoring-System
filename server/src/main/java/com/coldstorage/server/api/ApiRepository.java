package com.coldstorage.server.api;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Toàn bộ truy vấn SQL của REST API (đọc là chính). Mỗi lần gọi mượn một connection từ pool và trả lại ngay.
 * Kết quả là Map theo đúng tên trường JSON trong docs/API.md.
 */
public final class ApiRepository {

    private static final String SENSOR_SELECT = """
            SELECT s.id, s.name, s.location, s.status, s.enabled, s.last_seen_at,
                   t.min_temp, t.max_temp, t.breach_count, t.hysteresis,
                   r.temperature, r.humidity, r.door_open, r.measured_at,
                   COALESCE(a.cnt, 0) AS active_alerts
            FROM sensors s
            LEFT JOIN thresholds t ON t.sensor_id = s.id
            LEFT JOIN LATERAL (
                SELECT temperature, humidity, door_open, measured_at
                FROM readings WHERE sensor_id = s.id ORDER BY measured_at DESC LIMIT 1) r ON TRUE
            LEFT JOIN (SELECT sensor_id, count(*) AS cnt FROM alerts
                       WHERE status <> 'RESOLVED' GROUP BY sensor_id) a ON a.sensor_id = s.id
            """;

    private static final String ALERT_SELECT = """
            SELECT a.id, a.sensor_id, a.type, a.severity, a.status, a.message, a.reason,
                   a.value, a.threshold, a.raised_at, a.acknowledged_at, u.username AS acknowledged_by,
                   a.resolved_at
            FROM alerts a LEFT JOIN users u ON u.id = a.acknowledged_by
            """;

    private final DataSource ds;

    public ApiRepository(DataSource ds) {
        this.ds = ds;
    }

    // ---------- users ----------

    /** Tìm tài khoản theo username. */
    public Optional<UserRow> findUser(String username) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, username, password_hash, role FROM users WHERE username = ?")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new UserRow(rs.getLong("id"), rs.getString("username"),
                        rs.getString("password_hash"), rs.getString("role")));
            }
        }
    }

    public record UserRow(long id, String username, String passwordHash, String role) { }

    // ---------- sensors ----------

    public List<Map<String, Object>> listSensors() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(SENSOR_SELECT + " ORDER BY s.id");
             ResultSet rs = ps.executeQuery()) {
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                out.add(sensor(rs));
            }
            return out;
        }
    }

    public Optional<Map<String, Object>> findSensor(String id) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(SENSOR_SELECT + " WHERE s.id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(sensor(rs)) : Optional.empty();
            }
        }
    }

    private static Map<String, Object> sensor(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getString("id"));
        m.put("name", rs.getString("name"));
        m.put("location", rs.getString("location"));
        m.put("status", rs.getString("status"));
        m.put("enabled", rs.getBoolean("enabled"));
        m.put("lastSeenAt", iso(rs, "last_seen_at"));
        BigDecimal temp = rs.getBigDecimal("temperature");
        if (temp == null || rs.getObject("measured_at") == null) {
            m.put("latestReading", null);
        } else {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("temperature", temp);
            r.put("humidity", rs.getBigDecimal("humidity"));
            r.put("doorOpen", rs.getBoolean("door_open"));
            r.put("measuredAt", iso(rs, "measured_at"));
            m.put("latestReading", r);
        }
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("minTemp", rs.getBigDecimal("min_temp"));
        t.put("maxTemp", rs.getBigDecimal("max_temp"));
        t.put("breachCount", rs.getObject("breach_count") == null ? null : rs.getInt("breach_count"));
        t.put("hysteresis", rs.getBigDecimal("hysteresis"));
        m.put("threshold", t);
        m.put("activeAlertCount", rs.getInt("active_alerts"));
        return m;
    }

    // ---------- readings ----------

    /** interval: raw | 1m | 5m | 1h. Trả tối đa limit+1 dòng để caller phát hiện vượt giới hạn. */
    public List<Map<String, Object>> readings(String sensorId, Instant from, Instant to, String interval,
                                              int limit) throws SQLException {
        String sql;
        if (interval.equals("raw")) {
            sql = "SELECT measured_at AS ts, temperature, temperature AS min_temp, temperature AS max_temp, "
                    + "humidity, 1 AS count FROM readings WHERE sensor_id = ? AND measured_at >= ? "
                    + "AND measured_at < ? ORDER BY measured_at LIMIT ?";
        } else {
            String bin = switch (interval) {
                case "1m" -> "1 minute";
                case "5m" -> "5 minutes";
                case "1h" -> "1 hour";
                default -> throw ApiException.validation("interval phải là raw, 1m, 5m hoặc 1h");
            };
            sql = "SELECT date_bin('" + bin + "', measured_at, TIMESTAMPTZ '2000-01-01') AS ts, "
                    + "round(avg(temperature), 2) AS temperature, min(temperature) AS min_temp, "
                    + "max(temperature) AS max_temp, round(avg(humidity), 2) AS humidity, count(*) AS count "
                    + "FROM readings WHERE sensor_id = ? AND measured_at >= ? AND measured_at < ? "
                    + "GROUP BY 1 ORDER BY 1 LIMIT ?";
        }
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sensorId);
            ps.setTimestamp(2, Timestamp.from(from));
            ps.setTimestamp(3, Timestamp.from(to));
            ps.setInt(4, limit + 1);
            try (ResultSet rs = ps.executeQuery()) {
                List<Map<String, Object>> out = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("ts", iso(rs, "ts"));
                    p.put("temperature", rs.getBigDecimal("temperature"));
                    p.put("minTemp", rs.getBigDecimal("min_temp"));
                    p.put("maxTemp", rs.getBigDecimal("max_temp"));
                    p.put("humidity", rs.getBigDecimal("humidity"));
                    p.put("count", rs.getLong("count"));
                    out.add(p);
                }
                return out;
            }
        }
    }

    // ---------- thresholds ----------

    public Optional<Map<String, Object>> findThreshold(String sensorId) throws SQLException {
        try (Connection c = ds.getConnection()) {
            return findThreshold(c, sensorId);
        }
    }

    private Optional<Map<String, Object>> findThreshold(Connection c, String sensorId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT sensor_id, min_temp, max_temp, breach_count, hysteresis, updated_at "
                        + "FROM thresholds WHERE sensor_id = ?")) {
            ps.setString(1, sensorId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("sensorId", rs.getString("sensor_id"));
                m.put("minTemp", rs.getBigDecimal("min_temp"));
                m.put("maxTemp", rs.getBigDecimal("max_temp"));
                m.put("breachCount", rs.getInt("breach_count"));
                m.put("hysteresis", rs.getBigDecimal("hysteresis"));
                m.put("updatedAt", iso(rs, "updated_at"));
                return Optional.of(m);
            }
        }
    }

    /** Cập nhật ngưỡng; trả ngưỡng mới. Ném NOT_FOUND nếu sensor chưa có dòng thresholds. */
    public Map<String, Object> updateThreshold(String sensorId, BigDecimal min, BigDecimal max,
                                               int breachCount, BigDecimal hysteresis, long userId)
            throws SQLException {
        try (Connection c = ds.getConnection()) {
            int n;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE thresholds SET min_temp = ?, max_temp = ?, breach_count = ?, hysteresis = ?, "
                            + "updated_at = now(), updated_by = ? WHERE sensor_id = ?")) {
                ps.setBigDecimal(1, min);
                ps.setBigDecimal(2, max);
                ps.setInt(3, breachCount);
                ps.setBigDecimal(4, hysteresis);
                ps.setLong(5, userId);
                ps.setString(6, sensorId);
                n = ps.executeUpdate();
            }
            if (n == 0) {
                throw ApiException.notFound("Không tìm thấy ngưỡng của sensor " + sensorId);
            }
            return findThreshold(c, sensorId).orElseThrow();
        }
    }

    // ---------- alerts ----------

    /** Bộ lọc danh sách cảnh báo; các trường null nghĩa là không lọc. */
    public record AlertFilter(List<String> statuses, String type, String sensorId, Instant from, Instant to) { }

    public Map<String, Object> listAlerts(AlertFilter f, int page, int size) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> params = new ArrayList<>();
        if (f.statuses() != null && !f.statuses().isEmpty()) {
            where.append(" AND a.status IN (")
                    .append(String.join(",", java.util.Collections.nCopies(f.statuses().size(), "?")))
                    .append(")");
            params.addAll(f.statuses());
        }
        if (f.type() != null) {
            where.append(" AND a.type = ?");
            params.add(f.type());
        }
        if (f.sensorId() != null) {
            where.append(" AND a.sensor_id = ?");
            params.add(f.sensorId());
        }
        if (f.from() != null) {
            where.append(" AND a.raised_at >= ?");
            params.add(Timestamp.from(f.from()));
        }
        if (f.to() != null) {
            where.append(" AND a.raised_at < ?");
            params.add(Timestamp.from(f.to()));
        }
        try (Connection c = ds.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM alerts a" + where)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }
            List<Object> p2 = new ArrayList<>(params);
            p2.add(size);
            p2.add((long) (page - 1) * size);
            List<Map<String, Object>> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    ALERT_SELECT + where + " ORDER BY a.raised_at DESC, a.id DESC LIMIT ? OFFSET ?")) {
                bind(ps, p2);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(alert(rs));
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("items", items);
            out.put("page", page);
            out.put("size", size);
            out.put("total", total);
            return out;
        }
    }

    /** Đối tượng cảnh báo theo docs/API.md; Alert Engine dùng hàm này để dựng payload cho alert.raised. */
    public Optional<Map<String, Object>> findAlert(long id) throws SQLException {
        try (Connection c = ds.getConnection()) {
            return findAlert(c, id, false);
        }
    }

    private Optional<Map<String, Object>> findAlert(Connection c, long id, boolean lock) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                ALERT_SELECT + " WHERE a.id = ?" + (lock ? " FOR UPDATE OF a" : ""))) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(alert(rs)) : Optional.empty();
            }
        }
    }

    /**
     * Xác nhận cảnh báo (docs/API.md): HIGH/LOW/OFFLINE: ACTIVE → ACKNOWLEDGED; DATA_ANOMALY: ACTIVE → RESOLVED.
     * Trạng thái khác ACTIVE: 409. Trả đối tượng cảnh báo sau cập nhật.
     */
    public Map<String, Object> acknowledge(long alertId, long userId) throws SQLException {
        try (Connection c = ds.getConnection()) {
            boolean oldAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                Map<String, Object> cur = findAlert(c, alertId, true)
                        .orElseThrow(() -> ApiException.notFound("Không tìm thấy cảnh báo " + alertId));
                if (!"ACTIVE".equals(cur.get("status"))) {
                    throw ApiException.conflict("Cảnh báo đang ở trạng thái " + cur.get("status")
                            + ", không thể xác nhận");
                }
                boolean anomaly = "DATA_ANOMALY".equals(cur.get("type"));
                String sql = anomaly
                        ? "UPDATE alerts SET status = 'RESOLVED', acknowledged_at = now(), acknowledged_by = ?, "
                          + "resolved_at = now() WHERE id = ?"
                        : "UPDATE alerts SET status = 'ACKNOWLEDGED', acknowledged_at = now(), "
                          + "acknowledged_by = ? WHERE id = ?";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, userId);
                    ps.setLong(2, alertId);
                    ps.executeUpdate();
                }
                Map<String, Object> updated = findAlert(c, alertId, false).orElseThrow();
                c.commit();
                return updated;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(oldAuto);
            }
        }
    }

    private static Map<String, Object> alert(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("sensorId", rs.getString("sensor_id"));
        m.put("type", rs.getString("type"));
        m.put("severity", rs.getString("severity"));
        m.put("status", rs.getString("status"));
        m.put("message", rs.getString("message"));
        m.put("reason", rs.getString("reason"));
        m.put("value", rs.getBigDecimal("value"));
        m.put("threshold", rs.getBigDecimal("threshold"));
        m.put("raisedAt", iso(rs, "raised_at"));
        m.put("acknowledgedAt", iso(rs, "acknowledged_at"));
        m.put("acknowledgedBy", rs.getString("acknowledged_by"));
        m.put("resolvedAt", iso(rs, "resolved_at"));
        return m;
    }

    // ---------- summary / health ----------

    public Map<String, Object> summary(Instant now) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT (SELECT count(*) FROM sensors) AS total,
                            (SELECT count(*) FROM sensors WHERE status = 'ONLINE') AS online,
                            (SELECT count(*) FROM alerts WHERE status <> 'RESOLVED') AS active,
                            (SELECT count(*) FROM alerts WHERE status <> 'RESOLVED'
                                                          AND severity = 'CRITICAL') AS critical""");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            long total = rs.getLong("total");
            long online = rs.getLong("online");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sensorsTotal", total);
            m.put("sensorsOnline", online);
            m.put("sensorsOffline", total - online);
            m.put("activeAlerts", rs.getLong("active"));
            m.put("criticalAlerts", rs.getLong("critical"));
            m.put("updatedAt", now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
            return m;
        }
    }

    /** Số sensor ONLINE theo DB, hoặc -1 nếu DB lỗi. */
    public int onlineSensorsOrMinusOne() {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM sensors WHERE status = 'ONLINE'");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            return -1;
        }
    }

    // ---------- helpers ----------

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static String iso(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant().toString();
    }
}
