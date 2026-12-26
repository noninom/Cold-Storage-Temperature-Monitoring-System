package com.coldstorage.server.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiConfigTest {

    @Test
    void defaultsAndOverrides() {
        ApiConfig d = ApiConfig.from(Map.<String, String>of()::get);
        assertEquals(8080, d.port());
        assertEquals("0.0.0.0", d.bindHost());
        ApiConfig o = ApiConfig.from(Map.of("HTTP_PORT", "18080", "HTTP_BIND_HOST", "127.0.0.1")::get);
        assertEquals(18080, o.port());
        assertEquals("127.0.0.1", o.bindHost());
    }

    @Test
    void rejectsBadPort() {
        assertThrows(IllegalStateException.class, () -> ApiConfig.from(Map.of("HTTP_PORT", "abc")::get));
        assertThrows(IllegalStateException.class, () -> ApiConfig.from(Map.of("HTTP_PORT", "70000")::get));
    }
}
