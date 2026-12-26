package com.coldstorage.simulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CommandProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-21T08:30:00Z");

    private ExecutorService executor;
    private SensorClient first;
    private SensorClient second;
    private CommandProcessor processor;

    @BeforeEach
    void setUp() {
        executor = Executors.newCachedThreadPool();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        first = sensor(1, clock);
        second = sensor(2, clock);
        Map<String, SensorClient> sensors = new LinkedHashMap<>();
        sensors.put("S-001", first);
        sensors.put("S-002", second);
        processor = new CommandProcessor(sensors);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    private SensorClient sensor(int number, Clock clock) {
        return new SensorClient(SensorIds.format(number), SensorIds.token(number), "127.0.0.1", 1, 2000, clock,
                ReadingGenerator.forSensor(number, new Random(number)), new Backoff(new Random(number)), executor);
    }

    @Test
    void emptyLineDoesNothing() {
        CommandProcessor.Result result = processor.execute("   ");
        assertEquals("", result.output());
        assertFalse(result.quit());
    }

    @Test
    void quitAndExitStopTheConsole() {
        assertTrue(processor.execute("quit").quit());
        assertTrue(processor.execute("EXIT").quit());
    }

    @Test
    void helpListsEveryCommand() {
        String help = processor.execute("help").output();
        for (String word : new String[] {"list", "heat", "spike", "offline", "silent", "bad", "quit"}) {
            assertTrue(help.contains(word), "help thiếu lệnh " + word);
        }
    }

    @Test
    void listShowsEverySensor() {
        String output = processor.execute("list").output();
        assertTrue(output.contains("S-001"));
        assertTrue(output.contains("S-002"));
    }

    @Test
    void heatAddsTemperatureForTheGivenSensorOnly() {
        String output = processor.execute("HEAT 1 8 30").output();
        assertTrue(output.contains("S-001"));
        assertTrue(first.generator().next(NOW).temperature() > -14.0);
        assertTrue(second.generator().next(NOW).temperature() < -17.0);
    }

    @Test
    void spikeJumpsNextReadingOnce() {
        processor.execute("spike s-1 15");
        assertTrue(first.generator().next(NOW).temperature() > -8.0);
        assertTrue(first.generator().next(NOW).temperature() < -17.0);
    }

    @Test
    void offlineSetsDeadlineRelativeToClock() {
        processor.execute("offline 2 5");
        assertEquals(NOW.plusSeconds(5), second.offlineUntil());
        assertEquals(Instant.EPOCH, first.offlineUntil());
    }

    @Test
    void silentAllAppliesToEverySensor() {
        String output = processor.execute("silent all 7").output();
        assertTrue(output.contains("2 sensors"));
        assertEquals(NOW.plusSeconds(7), first.silentUntil());
        assertEquals(NOW.plusSeconds(7), second.silentUntil());
    }

    @Test
    void badQueuesOneMalformedMessage() {
        processor.execute("bad 1 range");
        assertEquals(BadKind.RANGE, first.pendingBad());
    }

    @Test
    void reportsFriendlyErrors() {
        assertTrue(processor.execute("bad 1 foo").output().startsWith("Error:"));
        assertTrue(processor.execute("heat 9 1 1").output().contains("No sensor S-009"));
        assertTrue(processor.execute("heat xx 1 1").output().contains("Invalid sensor id"));
        assertTrue(processor.execute("heat 1 2").output().contains("usage:"));
        assertTrue(processor.execute("heat 1 abc 5").output().contains("not a number"));
        assertTrue(processor.execute("offline 1 0").output().contains("positive integer"));
        assertTrue(processor.execute("dance").output().contains("Unknown command"));
    }
}
