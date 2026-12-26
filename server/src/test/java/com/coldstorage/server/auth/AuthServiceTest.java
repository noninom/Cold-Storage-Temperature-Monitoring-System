package com.coldstorage.server.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;

import com.coldstorage.server.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthServiceTest {

    private static final String SECRET =
        "unit-test-jwt-secret-at-least-32-bytes";

    private static final String PASSWORD =
        "unit-test-password";

    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-26T12:00:00Z"),
        ZoneOffset.UTC
    );

    private static final User ADMIN =
        new User(1L, "admin", Role.ADMIN);

    private static final User VIEWER =
        new User(2L, "viewer", Role.VIEWER);

    private static final PasswordHasher PASSWORD_HASHER =
        new PasswordHasher();

    private static final String PASSWORD_HASH =
        PASSWORD_HASHER.hash(PASSWORD);

    private final FakeUserRepository repository =
        new FakeUserRepository();

    private final AuthService authService =
        createService(CLOCK);

    private AuthService createService(Clock clock) {

        return AuthService.fromEnvironment(
            repository,
            PASSWORD_HASHER,
            Map.of("JWT_SECRET", SECRET),
            clock
        );
    }

    @Test
    void logsInAndReturnsTokenWithEightHourExpiry() {

        LoginResult result = authService.login(
            "admin",
            PASSWORD
        );

        assertFalse(result.token().isBlank());

        assertEquals(
            "admin",
            JWT.decode(result.token())
                .getClaim("username").asString()
        );

        assertEquals(ADMIN, result.user());

        assertEquals(
            CLOCK.instant().plus(Duration.ofHours(8)),
            result.expiresAt()
        );

        assertEquals(
            ADMIN,
            authService.verifyToken(result.token())
        );
    }

    @Test
    void rejectsIncorrectPassword() {

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.login(
                "admin",
                "wrong-password"
            )
        );
    }

    @Test
    void rejectsUnknownUser() {

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.login(
                "unknown-user",
                PASSWORD
            )
        );
    }

    @Test
    void rejectsMissingCredentials() {

        assertAuthError(
            400,
            "VALIDATION_ERROR",
            () -> authService.login(null, PASSWORD)
        );

        assertAuthError(
            400,
            "VALIDATION_ERROR",
            () -> authService.login("admin", "")
        );
    }

    @Test
    void rejectsMissingOrMalformedToken() {

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken(null)
        );

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken("")
        );

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken("invalid-token")
        );
    }

    @Test
    void rejectsExpiredToken() {

        String token = authService.login(
            "admin",
            PASSWORD
        ).token();

        Clock beforeExpiry = Clock.offset(
            CLOCK,
            Duration.ofHours(8).minusSeconds(1)
        );

        assertEquals(
            ADMIN,
            createService(beforeExpiry).verifyToken(token)
        );

        Clock expiredClock = Clock.offset(
            CLOCK,
            Duration.ofHours(8)
        );

        AuthService expiredService =
            createService(expiredClock);

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> expiredService.verifyToken(token)
        );
    }

    @Test
    void rejectsTamperedToken() {

        String token = authService.login(
            "admin",
            PASSWORD
        ).token();

        String[] parts = token.split("\\.");

        String signature = parts[2];

        char replacement =
            signature.charAt(0) == 'A' ? 'B' : 'A';

        parts[2] =
            replacement + signature.substring(1);

        String tamperedToken = String.join(".", parts);

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken(tamperedToken)
        );
    }

    @Test
    void rejectsTokenSignedWithDifferentSecret() {

        AuthService anotherService = new AuthService(
            repository,
            PASSWORD_HASHER,
            "another-unit-test-secret-at-least-32-bytes",
            CLOCK
        );

        String token = anotherService.login(
            "admin",
            PASSWORD
        ).token();

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken(token)
        );
    }

    @Test
    void allowsAdminPermission() {

        assertDoesNotThrow(
            () -> authService.requireAdmin(ADMIN)
        );
    }

    @Test
    void rejectsViewerForAdminPermission() {

        LoginResult result = authService.login(
            "viewer",
            PASSWORD
        );

        User verifiedUser =
            authService.verifyToken(result.token());

        assertEquals(VIEWER, verifiedUser);

        assertAuthError(
            403,
            "FORBIDDEN",
            () -> authService.requireAdmin(verifiedUser)
        );
    }

    @Test
    void rejectsTokenWhenUserNoLongerExists() {

        String token = authService.login(
            "admin",
            PASSWORD
        ).token();

        repository.users.remove("admin");

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken(token)
        );
    }

    @Test
    void rejectsTokenWhenRoleChanges() {

        String token = authService.login(
            "admin",
            PASSWORD
        ).token();

        repository.users.put(
            "admin",
            new UserRepository.Credentials(
                new User(1L, "admin", Role.VIEWER),
                PASSWORD_HASH
            )
        );

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken(token)
        );
    }

    @Test
    void returnsInternalErrorWhenDatabaseFails() {

        String token = authService.login(
            "admin",
            PASSWORD
        ).token();

        repository.databaseFailure = true;

        assertAuthError(
            500,
            "INTERNAL_ERROR",
            () -> authService.login("admin", PASSWORD)
        );

        assertAuthError(
            500,
            "INTERNAL_ERROR",
            () -> authService.verifyToken(token)
        );
    }

    @Test
    void rejectsMissingOrInvalidJwtSecret() {

        assertThrows(
            IllegalStateException.class,
            () -> AuthService.fromEnvironment(
                repository,
                PASSWORD_HASHER,
                Map.of(),
                CLOCK
            )
        );

        assertThrows(
            IllegalStateException.class,
            () -> new AuthService(
                repository,
                PASSWORD_HASHER,
                " ",
                CLOCK
            )
        );

        assertThrows(
            IllegalStateException.class,
            () -> new AuthService(
                repository,
                PASSWORD_HASHER,
                "too-short",
                CLOCK
            )
        );
    }

    @Test
    void rejectsTokenWithNoneAlgorithm() {

        String token = createTestToken(
            null,
            "ADMIN",
            Algorithm.none()
        );

        assertUnauthorizedToken(token);
    }

    @Test
    void rejectsTokenWithoutSubject() {

        String token = createTestToken(
            "sub",
            "ADMIN",
            Algorithm.HMAC256(SECRET)
        );

        assertUnauthorizedToken(token);
    }

    @Test
    void rejectsTokenWithoutUsername() {

        String token = createTestToken(
            "username",
            "ADMIN",
            Algorithm.HMAC256(SECRET)
        );

        assertUnauthorizedToken(token);
    }

    @Test
    void rejectsTokenWithoutRole() {

        String token = createTestToken(
            "role",
            "ADMIN",
            Algorithm.HMAC256(SECRET)
        );

        assertUnauthorizedToken(token);
    }

    @Test
    void rejectsTokenWithoutIssuedAt() {

        String token = createTestToken(
            "iat",
            "ADMIN",
            Algorithm.HMAC256(SECRET)
        );

        assertUnauthorizedToken(token);
    }

    @Test
    void rejectsTokenWithoutExpiration() {

        String token = createTestToken(
            "exp",
            "ADMIN",
            Algorithm.HMAC256(SECRET)
        );

        assertUnauthorizedToken(token);
    }

    @Test
    void rejectsTokenWithUnsupportedRole() {

        String token = createTestToken(
            null,
            "SUPER_ADMIN",
            Algorithm.HMAC256(SECRET)
        );

        assertUnauthorizedToken(token);
    }

    private String createTestToken(
        String omittedClaim,
        String role,
        Algorithm algorithm
    ) {

        JWTCreator.Builder builder = JWT.create()
            .withIssuer("coldstorage");

        if (!"sub".equals(omittedClaim)) {

            builder.withSubject("1");
        }

        if (!"username".equals(omittedClaim)) {

            builder.withClaim("username", "admin");
        }

        if (!"role".equals(omittedClaim)) {

            builder.withClaim("role", role);
        }

        if (!"iat".equals(omittedClaim)) {

            builder.withIssuedAt(CLOCK.instant());
        }

        if (!"exp".equals(omittedClaim)) {

            builder.withExpiresAt(
                CLOCK.instant().plus(Duration.ofHours(8))
            );
        }

        return builder.sign(algorithm);
    }

    private void assertUnauthorizedToken(String token) {

        assertAuthError(
            401,
            "UNAUTHORIZED",
            () -> authService.verifyToken(token)
        );
    }

    private void assertAuthError(
        int statusCode,
        String code,
        Executable executable
    ) {

        AuthException exception = assertThrows(
            AuthException.class,
            executable
        );

        assertEquals(
            statusCode,
            exception.getStatusCode()
        );

        assertEquals(
            code,
            exception.getCode()
        );

        assertEquals(
            code,
            exception.toResponse().error().code()
        );

        assertFalse(
            exception.toResponse().error().message()
                .isBlank()
        );
    }

    private static final class FakeUserRepository
        implements UserRepository {

        private final Map<String, Credentials> users =
            new HashMap<>();

        private boolean databaseFailure;

        private FakeUserRepository() {

            users.put(
                "admin",
                new Credentials(ADMIN, PASSWORD_HASH)
            );

            users.put(
                "viewer",
                new Credentials(VIEWER, PASSWORD_HASH)
            );
        }

        @Override
        public Optional<Credentials> findByUsername(
            String username
        ) throws SQLException {

            checkDatabase();

            return Optional.ofNullable(
                users.get(username)
            );
        }

        @Override
        public Optional<User> findById(
            long id
        ) throws SQLException {

            checkDatabase();

            return users.values()
                .stream()
                .map(Credentials::user)
                .filter(user -> user.id() == id)
                .findFirst();
        }

        @Override
        public boolean isEmpty() {

            return users.isEmpty();
        }

        @Override
        public boolean seedIfEmpty(
            NewUser admin,
            Optional<NewUser> viewer
        ) {

            throw new UnsupportedOperationException(
                "Not used in AuthService tests"
            );
        }

        private void checkDatabase() throws SQLException {

            if (databaseFailure) {

                throw new SQLException(
                    "Simulated database failure"
                );
            }
        }
    }
}
