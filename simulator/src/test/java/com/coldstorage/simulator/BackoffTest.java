package com.coldstorage.simulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class BackoffTest {

    /** Random luôn trả 0.5, nên jitter = 0 và delay đúng bằng mốc cơ sở. */
    private static final class MidRandom extends Random {
        private static final long serialVersionUID = 1L;

        @Override
        public double nextDouble() {
            return 0.5;
        }
    }

    @Test
    void followsProtocolSequenceAndCapsAtThirtySeconds() {
        Backoff backoff = new Backoff(new MidRandom());
        long[] expected = {1000, 2000, 4000, 8000, 16000, 30000, 30000, 30000};
        for (long base : expected) {
            assertEquals(base, backoff.nextDelayMs());
        }
    }

    @Test
    void resetReturnsToOneSecond() {
        Backoff backoff = new Backoff(new MidRandom());
        backoff.nextDelayMs();
        backoff.nextDelayMs();
        backoff.nextDelayMs();
        backoff.reset();
        assertEquals(1000, backoff.nextDelayMs());
    }

    @Test
    void jitterStaysWithinTwentyPercent() {
        Backoff backoff = new Backoff(new Random(42));
        long[] bases = {1000, 2000, 4000, 8000, 16000, 30000};
        for (int round = 0; round < 200; round++) {
            backoff.reset();
            for (long base : bases) {
                long delay = backoff.nextDelayMs();
                assertTrue(delay >= Math.floor(base * 0.8) && delay <= Math.ceil(base * 1.2),
                        "delay " + delay + " ngoài ±20% của " + base);
            }
        }
    }
}
