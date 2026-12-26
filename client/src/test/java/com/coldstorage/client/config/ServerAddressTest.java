package com.coldstorage.client.config;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ServerAddressTest {
    @Test void parsesDefaultLocalhost() {
        var a = ServerAddress.parse("localhost:8080");
        assertEquals("localhost", a.host()); assertEquals(8080, a.port());
        assertEquals("http://localhost:8080/api/v1", a.apiBaseUrl());
    }
    @Test void parsesLanAddressForSecondMachineDemo() {
        var a = ServerAddress.parse("192.168.1.10:8080");
        assertEquals("192.168.1.10", a.host());
        assertTrue(a.webSocketUri("tok").toString().contains("ws://192.168.1.10:8080/ws?token=tok"));
    }
    @Test void acceptsHttpPrefixAndBlankFallsBackToDefault() {
        assertEquals("localhost", ServerAddress.parse("http://localhost:8080").host());
        assertEquals(ServerAddress.DEFAULT_TEXT, ServerAddress.parse("").toString());
        assertEquals(ServerAddress.DEFAULT_TEXT, ServerAddress.parse(null).toString());
    }
    @Test void rejectsBadPort() {
        assertThrows(IllegalArgumentException.class, () -> ServerAddress.parse("localhost:99999"));
        assertThrows(IllegalArgumentException.class, () -> ServerAddress.parse("localhost"));
        assertThrows(IllegalArgumentException.class, () -> ServerAddress.parse("localhost:abc"));
    }
}
