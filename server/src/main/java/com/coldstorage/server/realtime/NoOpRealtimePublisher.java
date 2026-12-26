package com.coldstorage.server.realtime;

public final class NoOpRealtimePublisher
    implements RealtimePublisher {

    @Override
    public void publish(String event, Object data) {
        // Realtime delivery will be integrated by the WebSocket module.
    }
}
