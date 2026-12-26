package com.coldstorage.server.realtime;

public interface RealtimePublisher {

    void publish(String event, Object data);
}
