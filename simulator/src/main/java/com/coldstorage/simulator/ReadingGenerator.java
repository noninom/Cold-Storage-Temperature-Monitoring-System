package com.coldstorage.simulator;

import java.time.Instant;
import java.util.Random;

/**
 * Sinh số đo giả lập cho một sensor: dao động quanh giá trị trung bình (random walk có hồi về trung bình),
 * kèm độ ẩm, cửa mở ngẫu nhiên, và các tác động gây lỗi (tăng nhiệt kéo dài, nhảy vọt một lần).
 */
public final class ReadingGenerator {

    /** Kho đông quanh -20°C. */
    public static final Profile FREEZER = new Profile(-20.0, 1.0);
    /** Kho mát quanh 4°C. */
    public static final Profile CHILLER = new Profile(4.0, 1.0);

    static final double DOOR_PROBABILITY = 0.05;
    static final double DOOR_BUMP = 0.4;
    static final double HUMIDITY_MIN = 50.0;
    static final double HUMIDITY_MAX = 80.0;

    public record Profile(double mean, double amplitude) {
    }

    private final Profile profile;
    private final Random random;
    private double value;
    private double humidity = 65.0;
    private double heatDelta;
    private Instant heatUntil = Instant.EPOCH;
    private Double pendingSpike;

    public ReadingGenerator(Profile profile, Random random) {
        this.profile = profile;
        this.random = random;
        this.value = profile.mean();
    }

    /** Sensor số 4 và 5 là kho mát, các sensor còn lại là kho đông (khớp dữ liệu seed). */
    public static ReadingGenerator forSensor(int number, Random random) {
        return new ReadingGenerator(number == 4 || number == 5 ? CHILLER : FREEZER, random);
    }

    public synchronized Reading next(Instant now) {
        double reversion = (profile.mean() - value) * 0.15;
        double noise = random.nextGaussian() * 0.12;
        value = clamp(value + reversion + noise, profile.mean() - profile.amplitude(), profile.mean() + profile.amplitude());

        double temperature = value;
        boolean doorOpen = random.nextDouble() < DOOR_PROBABILITY;
        if (doorOpen) {
            temperature += DOOR_BUMP;
        }
        if (now.isBefore(heatUntil)) {
            temperature += heatDelta;
        }
        if (pendingSpike != null) {
            temperature += pendingSpike;
            pendingSpike = null;
        }
        humidity = clamp(humidity + random.nextGaussian() * 0.8, HUMIDITY_MIN, HUMIDITY_MAX);
        return new Reading(round2(temperature), round2(humidity), doorOpen);
    }

    /** Cộng thêm deltaC vào mọi số đo cho tới thời điểm until. */
    public synchronized void heat(double deltaC, Instant until) {
        this.heatDelta = deltaC;
        this.heatUntil = until;
    }

    /** Số đo kế tiếp nhảy vọt thêm deltaC, chỉ một lần. */
    public synchronized void spike(double deltaC) {
        this.pendingSpike = deltaC;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
