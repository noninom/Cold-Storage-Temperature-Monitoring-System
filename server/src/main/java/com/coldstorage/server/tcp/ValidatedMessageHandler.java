package com.coldstorage.server.tcp;

import com.coldstorage.server.protocol.ProtocolMessage;

import java.sql.SQLException;

@FunctionalInterface
public interface ValidatedMessageHandler {

    void handle(
        String sensorId,
        ProtocolMessage message
    ) throws SQLException;
}
