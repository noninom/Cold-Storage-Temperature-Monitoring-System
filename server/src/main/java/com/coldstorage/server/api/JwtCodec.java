package com.coldstorage.server.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** JWT HS256 tối giản (header.payload.signature), không phụ thuộc thư viện ngoài. */
public final class JwtCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    private static final String HEADER = B64.encodeToString(
            "{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final byte[] secret;
    private final Clock clock;
    private final Duration ttl;

    public JwtCodec(String secret, Duration ttl, Clock clock) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.ttl = ttl;
        this.clock = clock;
    }

    public Instant expiryFromNow() {
        return clock.instant().plus(ttl).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    /** Phát token hết hạn tại {@code expiresAt}. */
    public String issue(AuthUser user, Instant expiresAt) {
        try {
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("sub", String.valueOf(user.id()));
            claims.put("username", user.username());
            claims.put("role", user.role());
            claims.put("iat", clock.instant().getEpochSecond());
            claims.put("exp", expiresAt.getEpochSecond());
            String payload = B64.encodeToString(MAPPER.writeValueAsBytes(claims));
            String signingInput = HEADER + "." + payload;
            return signingInput + "." + B64.encodeToString(hmac(signingInput));
        } catch (Exception e) {
            throw new IllegalStateException("Không tạo được JWT", e);
        }
    }

    /** Trả empty nếu chữ ký sai, hết hạn hoặc sai định dạng. */
    public Optional<AuthUser> verify(String token) {
        if (token == null) {
            return Optional.empty();
        }
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 3 || !HEADER.equals(parts[0])) {
                return Optional.empty();
            }
            byte[] expected = hmac(parts[0] + "." + parts[1]);
            byte[] actual = B64D.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                return Optional.empty();
            }
            JsonNode claims = MAPPER.readTree(B64D.decode(parts[1]));
            long exp = claims.path("exp").asLong(0);
            if (exp <= clock.instant().getEpochSecond()) {
                return Optional.empty();
            }
            String role = claims.path("role").asText("");
            if (!role.equals("ADMIN") && !role.equals("VIEWER")) {
                return Optional.empty();
            }
            return Optional.of(new AuthUser(Long.parseLong(claims.path("sub").asText()),
                    claims.path("username").asText(), role));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private byte[] hmac(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }
}
