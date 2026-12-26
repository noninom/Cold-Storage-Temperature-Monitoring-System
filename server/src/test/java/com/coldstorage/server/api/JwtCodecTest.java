package com.coldstorage.server.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class JwtCodecTest {

    private static final Instant T0 = Instant.parse("2026-12-21T08:00:00Z");
    private final AuthUser admin = new AuthUser(7, "admin", "ADMIN");

    private JwtCodec codec(String secret, Instant now) {
        return new JwtCodec(secret, Duration.ofHours(8), Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void roundTrip() {
        JwtCodec c = codec("secret-secret-secret", T0);
        String token = c.issue(admin, c.expiryFromNow());
        assertEquals(3, token.split("\\.").length);
        assertEquals(admin, c.verify(token).orElseThrow());
        assertEquals(T0.plus(Duration.ofHours(8)), c.expiryFromNow());
    }

    @Test
    void expiresAfterEightHours() {
        JwtCodec issuer = codec("secret-secret-secret", T0);
        String token = issuer.issue(admin, issuer.expiryFromNow());
        assertTrue(codec("secret-secret-secret", T0.plus(Duration.ofHours(8)).minusSeconds(1)).verify(token).isPresent());
        assertTrue(codec("secret-secret-secret", T0.plus(Duration.ofHours(8))).verify(token).isEmpty());
    }

    @Test
    void rejectsWrongSecretTamperingAndGarbage() {
        JwtCodec c = codec("secret-secret-secret", T0);
        String token = c.issue(admin, c.expiryFromNow());
        assertTrue(codec("other-secret-other-secret", T0).verify(token).isEmpty());
        String[] p = token.split("\\.");
        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"7\",\"username\":\"admin\",\"role\":\"ADMIN\",\"exp\":" + T0.plusSeconds(99999999).getEpochSecond() + "}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(c.verify(p[0] + "." + forgedPayload + "." + p[2]).isEmpty());
        assertTrue(c.verify(p[0] + "." + p[1] + ".").isEmpty());
        assertTrue(c.verify("").isEmpty());
        assertTrue(c.verify(null).isEmpty());
        assertTrue(c.verify("a.b").isEmpty());
        assertTrue(c.verify("a.b.c.d").isEmpty());
        // alg=none
        String none = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(c.verify(none + "." + p[1] + ".").isEmpty());
        assertTrue(c.verify(none + "." + p[1] + "." + p[2]).isEmpty());
    }
}
