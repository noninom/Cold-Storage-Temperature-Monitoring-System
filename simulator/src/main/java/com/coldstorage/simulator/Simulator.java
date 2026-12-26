package com.coldstorage.simulator;

import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Tạo và điều khiển một nhóm sensor giả lập, mỗi sensor có kết nối TCP riêng. */
public final class Simulator {

    private static final Logger LOG = LoggerFactory.getLogger(Simulator.class);

    private final SimulatorConfig config;
    private final ExecutorService executor;
    private final Map<String, SensorClient> sensors = new LinkedHashMap<>();

    public Simulator(SimulatorConfig config, Clock clock, Random random) {
        this.config = config;
        AtomicInteger threadNumber = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "sim-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.executor = Executors.newCachedThreadPool(factory);

        for (int i = 0; i < config.sensors(); i++) {
            int number = config.start() + i;
            String id = SensorIds.format(number);
            sensors.put(id, new SensorClient(
                    id,
                    SensorIds.token(number),
                    config.host(),
                    config.port(),
                    config.intervalMs(),
                    clock,
                    ReadingGenerator.forSensor(number, new Random(random.nextLong())),
                    new Backoff(new Random(random.nextLong())),
                    executor));
        }
    }

    public Map<String, SensorClient> sensors() {
        return Collections.unmodifiableMap(sensors);
    }

    public void start() {
        String first = sensors.keySet().iterator().next();
        String last = sensors.keySet().stream().reduce((x, y) -> y).orElse(first);
        LOG.info("Starting {} sensor(s) {}..{} against {}:{}, interval {} ms",
                sensors.size(), first, last, config.host(), config.port(), config.intervalMs());
        sensors.values().forEach(executor::execute);
    }

    public void stop() {
        sensors.values().forEach(SensorClient::stop);
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
