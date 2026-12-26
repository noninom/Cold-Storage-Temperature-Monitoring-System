package com.coldstorage.simulator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Xử lý lệnh gõ trong console để gây lỗi lúc demo. Chỉ trả về chuỗi kết quả, không tự in ra.
 * Thông báo dùng tiếng Anh để hiển thị đúng trên console Windows.
 */
public final class CommandProcessor {

    /** Kết quả một lệnh: nội dung in ra và cờ thoát. */
    public record Result(String output, boolean quit) {
    }

    static final String HELP = """
            Commands (<id> is S-001, 1, or all):
              list                              show the state of every sensor
              heat <id> <deltaC> <seconds>      add deltaC to the temperature for a while (e.g. heat 1 8 30)
              spike <id> <deltaC>               next reading jumps by deltaC once (e.g. spike 1 15)
              offline <id> <seconds>            drop the connection and stay away, then reconnect
              silent <id> <seconds>             keep the connection but send nothing
              bad <id> <json|version|type|range>  send one malformed message
              help                              show this help
              quit                              stop the simulator""";

    private final Map<String, SensorClient> sensors;

    public CommandProcessor(Map<String, SensorClient> sensors) {
        this.sensors = sensors;
    }

    public Result execute(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return new Result("", false);
        }
        String[] parts = trimmed.split("\\s+");
        String command = parts[0].toLowerCase(Locale.ROOT);
        try {
            return switch (command) {
                case "help", "?" -> ok(HELP);
                case "list" -> ok(list());
                case "quit", "exit" -> new Result("Stopping...", true);
                case "heat" -> heat(parts);
                case "spike" -> spike(parts);
                case "offline" -> offline(parts);
                case "silent" -> silent(parts);
                case "bad" -> bad(parts);
                default -> ok("Unknown command: " + command + ". Type 'help' for the list of commands.");
            };
        } catch (IllegalArgumentException e) {
            return ok("Error: " + e.getMessage());
        }
    }

    private Result heat(String[] parts) {
        requireArgs(parts, 4, "heat <id> <deltaC> <seconds>");
        List<SensorClient> targets = targets(parts[1]);
        double delta = decimal(parts[2]);
        long seconds = positiveSeconds(parts[3]);
        targets.forEach(sensor -> sensor.heat(delta, Duration.ofSeconds(seconds)));
        return ok(names(targets) + ": +" + delta + " C for " + seconds + " s");
    }

    private Result spike(String[] parts) {
        requireArgs(parts, 3, "spike <id> <deltaC>");
        List<SensorClient> targets = targets(parts[1]);
        double delta = decimal(parts[2]);
        targets.forEach(sensor -> sensor.spike(delta));
        return ok(names(targets) + ": next reading jumps by " + delta + " C");
    }

    private Result offline(String[] parts) {
        requireArgs(parts, 3, "offline <id> <seconds>");
        List<SensorClient> targets = targets(parts[1]);
        long seconds = positiveSeconds(parts[2]);
        targets.forEach(sensor -> sensor.offline(Duration.ofSeconds(seconds)));
        return ok(names(targets) + ": offline for " + seconds + " s");
    }

    private Result silent(String[] parts) {
        requireArgs(parts, 3, "silent <id> <seconds>");
        List<SensorClient> targets = targets(parts[1]);
        long seconds = positiveSeconds(parts[2]);
        targets.forEach(sensor -> sensor.silent(Duration.ofSeconds(seconds)));
        return ok(names(targets) + ": silent for " + seconds + " s");
    }

    private Result bad(String[] parts) {
        requireArgs(parts, 3, "bad <id> <json|version|type|range>");
        List<SensorClient> targets = targets(parts[1]);
        BadKind kind = BadKind.parse(parts[2]);
        targets.forEach(sensor -> sensor.bad(kind));
        return ok(names(targets) + ": next message will be a bad one (" + kind + ")");
    }

    private String list() {
        StringBuilder out = new StringBuilder();
        sensors.values().forEach(sensor -> out.append(sensor.describe()).append(System.lineSeparator()));
        return out.toString().stripTrailing();
    }

    private List<SensorClient> targets(String token) {
        if ("all".equalsIgnoreCase(token)) {
            return new ArrayList<>(sensors.values());
        }
        String id = SensorIds.normalize(token);
        if (id == null) {
            throw new IllegalArgumentException("Invalid sensor id: " + token);
        }
        SensorClient sensor = sensors.get(id);
        if (sensor == null) {
            throw new IllegalArgumentException("No sensor " + id + " in this simulator run");
        }
        return List.of(sensor);
    }

    private static String names(List<SensorClient> targets) {
        return targets.size() == 1 ? targets.get(0).sensorId() : targets.size() + " sensors";
    }

    private static void requireArgs(String[] parts, int expected, String usage) {
        if (parts.length != expected) {
            throw new IllegalArgumentException("usage: " + usage);
        }
    }

    private static double decimal(String text) {
        try {
            double value = Double.parseDouble(text.replace(',', '.'));
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number: " + text);
        }
    }

    private static long positiveSeconds(String text) {
        try {
            long value = Long.parseLong(text);
            if (value <= 0) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("seconds must be a positive integer: " + text);
        }
    }

    private static Result ok(String text) {
        return new Result(text, false);
    }
}
