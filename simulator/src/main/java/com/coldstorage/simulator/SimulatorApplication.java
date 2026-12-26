package com.coldstorage.simulator;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;

/** Điểm vào của Sensor Simulator. Xem simulator/README.md. */
public final class SimulatorApplication {

    private SimulatorApplication() {
    }

    public static void main(String[] args) throws InterruptedException {
        if (Arrays.asList(args).contains("--help") || Arrays.asList(args).contains("-h")) {
            System.out.println(SimulatorConfig.USAGE);
            return;
        }

        SimulatorConfig config;
        try {
            config = SimulatorConfig.parse(args, System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println();
            System.err.println(SimulatorConfig.USAGE);
            System.exit(2);
            return;
        }

        Simulator simulator = new Simulator(config, Clock.systemUTC(), new Random());
        CountDownLatch shutdown = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            simulator.stop();
            shutdown.countDown();
        }, "sim-shutdown"));

        simulator.start();
        runConsole(new CommandProcessor(simulator.sensors()), shutdown);
        simulator.stop();
    }

    /** Đọc lệnh từ stdin. Nếu stdin bị đóng (chạy nền) thì giữ chương trình chạy tới khi bị dừng (Ctrl+C). */
    private static void runConsole(CommandProcessor processor, CountDownLatch shutdown) throws InterruptedException {
        System.out.println("Simulator running. Type 'help' for commands, 'quit' to stop (or press Ctrl+C).");
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line;
            while ((line = in.readLine()) != null) {
                CommandProcessor.Result result = processor.execute(line);
                if (!result.output().isEmpty()) {
                    System.out.println(result.output());
                }
                if (result.quit()) {
                    return;
                }
            }
        } catch (IOException e) {
            // stdin không dùng được: chạy nền
        }
        shutdown.await();
    }
}
