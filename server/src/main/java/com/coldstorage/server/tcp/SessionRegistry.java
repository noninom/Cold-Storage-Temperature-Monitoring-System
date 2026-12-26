package com.coldstorage.server.tcp;

import com.coldstorage.server.alert.AlertService;
import com.coldstorage.server.protocol.ProtocolMessage;
import com.coldstorage.server.realtime.NoOpRealtimePublisher;
import com.coldstorage.server.realtime.RealtimePublisher;
import com.coldstorage.server.repository.SensorRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.Socket;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class SessionRegistry {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(SessionRegistry.class);

    private static final int LOCK_COUNT = 64;

    private final Map<String, Socket> sessions =
        new ConcurrentHashMap<>();

    private final Object[] locks =
        new Object[LOCK_COUNT];

    private final SensorRepository sensorRepository;
    private final AlertService alertService;
    private final RealtimePublisher publisher;

    public SessionRegistry(
        SensorRepository sensorRepository,
        AlertService alertService
    ) {

        this(
            sensorRepository,
            alertService,
            new NoOpRealtimePublisher()
        );
    }

    public SessionRegistry(
        SensorRepository sensorRepository,
        AlertService alertService,
        RealtimePublisher publisher
    ) {

        this.sensorRepository = sensorRepository;
        this.alertService = alertService;
        this.publisher = publisher;

        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
    }

    public void register(
        String sensorId,
        Socket socket,
        Instant seenAt
    ) throws SQLException {

        synchronized (lockFor(sensorId)) {

            SensorRepository.StatusUpdate update =
                sensorRepository.markOnline(sensorId, seenAt);

            Socket previous = sessions.put(
                sensorId,
                socket
            );

            if (previous != null && previous != socket) {

                LOGGER.info(
                    "Replacing existing session for sensor {}",
                    sensorId
                );

                closeSocket(previous);
            }

            publishStatus(sensorId, "ONLINE", update);

            try {

                alertService.onSensorOnline(
                    sensorId,
                    seenAt
                );

            } catch (SQLException | RuntimeException e) {

                LOGGER.error(
                    "Failed to resolve offline alert for sensor {}",
                    sensorId,
                    e
                );
            }
        }
    }

    public boolean processMessage(
        String sensorId,
        Socket socket,
        Instant seenAt,
        ProtocolMessage message,
        ValidatedMessageHandler handler
    ) throws SQLException {

        synchronized (lockFor(sensorId)) {

            if (sessions.get(sensorId) != socket) {
                return false;
            }

            sensorRepository.updateLastSeen(
                sensorId,
                seenAt
            );

            handler.handle(sensorId, message);

            return true;
        }
    }

    public void unregister(
        String sensorId,
        Socket socket,
        boolean timedOut,
        Instant occurredAt
    ) {

        synchronized (lockFor(sensorId)) {

            if (sessions.get(sensorId) != socket) {
                return;
            }

            sessions.remove(sensorId);

            // Reset consecutive violation counters
            // whenever the current session disconnects.
            alertService.resetSensor(sensorId);

            try {

                SensorRepository.StatusUpdate update =
                    sensorRepository.markOffline(sensorId);

                publishStatus(sensorId, "OFFLINE", update);

                LOGGER.info(
                    "Sensor {} is OFFLINE",
                    sensorId
                );

            } catch (SQLException e) {

                LOGGER.error(
                    "Failed to mark sensor {} offline",
                    sensorId,
                    e
                );

                return;
            }

            // Raise SENSOR_OFFLINE only after the database
            // status update succeeds and the session expires.
            if (timedOut) {

                try {

                    alertService.onSensorOffline(
                        sensorId,
                        occurredAt
                    );

                } catch (SQLException | RuntimeException e) {

                    LOGGER.error(
                        "Failed to raise offline alert for sensor {}",
                        sensorId,
                        e
                    );
                }
            }
        }
    }

    public boolean isCurrent(
        String sensorId,
        Socket socket
    ) {

        synchronized (lockFor(sensorId)) {

            return sessions.get(sensorId) == socket;
        }
    }

    private void publishStatus(
        String sensorId,
        String status,
        SensorRepository.StatusUpdate update
    ) {

        if (!update.changed()) {
            return;
        }

        Map<String, Object> data = new LinkedHashMap<>();

        data.put("sensorId", sensorId);
        data.put("status", status);

        data.put(
            "lastSeenAt",
            update.lastSeenAt() == null
                ? null
                : update.lastSeenAt().toString()
        );

        try {

            publisher.publish("sensor.status", data);

        } catch (RuntimeException e) {

            LOGGER.error(
                "Failed to publish sensor status for {}",
                sensorId,
                e
            );
        }
    }

    private Object lockFor(String sensorId) {

        int index = Math.floorMod(
            sensorId.hashCode(),
            locks.length
        );

        return locks[index];
    }

    private void closeSocket(Socket socket) {

        try {

            socket.close();

        } catch (IOException e) {

            LOGGER.warn(
                "Failed to close replaced sensor session",
                e
            );
        }
    }
}
