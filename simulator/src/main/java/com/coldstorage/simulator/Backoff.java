package com.coldstorage.simulator;

import java.util.Random;

/**
 * Backoff kết nối lại theo docs/PROTOCOL.md mục 6: 1s, 2s, 4s, 8s, 16s, 30s (tối đa), cộng jitter ±20%.
 * Gọi reset() sau khi nhận AUTH_ACK để quay về 1s. Không an toàn đa luồng; mỗi sensor dùng một bản riêng.
 */
public final class Backoff {

    static final long[] STEPS_MS = {1_000, 2_000, 4_000, 8_000, 16_000, 30_000};
    static final double JITTER = 0.2;

    private final Random random;
    private int index;

    public Backoff(Random random) {
        this.random = random;
    }

    public long nextDelayMs() {
        long base = STEPS_MS[Math.min(index, STEPS_MS.length - 1)];
        if (index < STEPS_MS.length - 1) {
            index++;
        }
        double factor = 1 + (random.nextDouble() * 2 - 1) * JITTER;
        return Math.round(base * factor);
    }

    public void reset() {
        index = 0;
    }
}
