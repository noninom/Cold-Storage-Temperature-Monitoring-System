package com.coldstorage.server.auth;

import com.coldstorage.server.repository.JdbcUserRepository;
import com.coldstorage.server.repository.UserRepository;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class AuthIntegrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:16");

    private static final String ADMIN_USERNAME =
        "test-admin";

    private static final String ADMIN_PASSWORD =
        "integration-test-admin-password";

    private static final String VIEWER_USERNAME =
        "test-viewer";

    private static final String VIEWER_PASSWORD =
        "integration-test-viewer-password";

    private static final String JWT_SECRET =
        "integration-test-jwt-secret-at-least-32-bytes";

    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-26T12:00:00Z"),
        ZoneOffset.UTC
    );

    private static final Map<String, String> ADMIN_ENV =
        Map.of(
            "ADMIN_USERNAME", ADMIN_USERNAME,
            "ADMIN_PASSWORD", ADMIN_PASSWORD,
            "JWT_SECRET", JWT_SECRET
        );

    private static HikariDataSource dataSource;

    private final PasswordHasher passwordHasher =
        new PasswordHasher();

    private UserRepository userRepository;

    private UserBootstrap userBootstrap;

    @BeforeAll
    static void setUp() {

        HikariConfig config = new HikariConfig();

        config.setJdbcUrl(POSTGRES.getJdbcUrl());
        config.setUsername(POSTGRES.getUsername());
        config.setPassword(POSTGRES.getPassword());

        dataSource = new HikariDataSource(config);

        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate();
    }

    @AfterAll
    static void tearDown() {

        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void resetUsers() throws SQLException {

        try (
            Connection connection =
                dataSource.getConnection();

            Statement statement =
                connection.createStatement()
        ) {

            statement.executeUpdate(
                "DELETE FROM users"
            );
        }

        userRepository =
            new JdbcUserRepository(dataSource);

        userBootstrap = new UserBootstrap(
            userRepository,
            passwordHasher
        );
    }

    @Test
    void createsAdminWithBcryptHashWhenUsersTableIsEmpty()
        throws SQLException {

        assertTrue(userRepository.isEmpty());

        userBootstrap.initialize(ADMIN_ENV);

        UserRepository.Credentials credentials =
            userRepository.findByUsername(ADMIN_USERNAME)
                .orElseThrow();

        assertEquals(
            ADMIN_USERNAME,
            credentials.user().username()
        );

        assertEquals(
            Role.ADMIN,
            credentials.user().role()
        );

        assertNotEquals(
            ADMIN_PASSWORD,
            credentials.passwordHash()
        );

        assertTrue(
            passwordHasher.matches(
                ADMIN_PASSWORD,
                credentials.passwordHash()
            )
        );

        assertEquals(
            credentials.user(),
            userRepository.findById(
                credentials.user().id()
            ).orElseThrow()
        );
    }

    @Test
    void createsOptionalViewer()
        throws SQLException {

        Map<String, String> environment =
            new HashMap<>(ADMIN_ENV);

        environment.put(
            "VIEWER_USERNAME",
            VIEWER_USERNAME
        );

        environment.put(
            "VIEWER_PASSWORD",
            VIEWER_PASSWORD
        );

        userBootstrap.initialize(environment);

        assertEquals(
            Role.ADMIN,
            userRepository.findByUsername(ADMIN_USERNAME)
                .orElseThrow()
                .user()
                .role()
        );

        UserRepository.Credentials viewer =
            userRepository.findByUsername(VIEWER_USERNAME)
                .orElseThrow();

        assertEquals(
            Role.VIEWER,
            viewer.user().role()
        );

        assertTrue(
            passwordHasher.matches(
                VIEWER_PASSWORD,
                viewer.passwordHash()
            )
        );

        LoginResult result = createService(CLOCK)
            .login(VIEWER_USERNAME, VIEWER_PASSWORD);

        assertEquals(
            viewer.user(),
            createService(CLOCK)
                .verifyToken(result.token())
        );

        AuthException exception = assertThrows(
            AuthException.class,
            () -> createService(CLOCK)
                .requireAdmin(result.user())
        );

        assertEquals(403, exception.getStatusCode());

        assertEquals(
            "FORBIDDEN",
            exception.getCode()
        );
    }

    @Test
    void doesNotOverwriteExistingUsers()
        throws SQLException {

        userBootstrap.initialize(ADMIN_ENV);

        UserRepository.Credentials original =
            userRepository.findByUsername(ADMIN_USERNAME)
                .orElseThrow();

        Map<String, String> changedEnvironment =
            new HashMap<>(ADMIN_ENV);

        changedEnvironment.put(
            "ADMIN_PASSWORD",
            "changed-test-password"
        );

        changedEnvironment.put(
            "VIEWER_USERNAME",
            VIEWER_USERNAME
        );

        changedEnvironment.put(
            "VIEWER_PASSWORD",
            VIEWER_PASSWORD
        );

        userBootstrap.initialize(changedEnvironment);

        UserRepository.Credentials current =
            userRepository.findByUsername(ADMIN_USERNAME)
                .orElseThrow();

        assertEquals(
            original.user(),
            current.user()
        );

        assertEquals(
            original.passwordHash(),
            current.passwordHash()
        );

        assertTrue(
            userRepository.findByUsername(VIEWER_USERNAME)
                .isEmpty()
        );
    }

    @Test
    void rejectsMissingAdminConfiguration()
        throws SQLException {

        assertThrows(
            IllegalStateException.class,
            () -> userBootstrap.initialize(Map.of())
        );

        assertTrue(userRepository.isEmpty());
    }

    @Test
    void rejectsIncompleteViewerConfiguration()
        throws SQLException {

        Map<String, String> environment =
            new HashMap<>(ADMIN_ENV);

        environment.put(
            "VIEWER_USERNAME",
            VIEWER_USERNAME
        );

        assertThrows(
            IllegalStateException.class,
            () -> userBootstrap.initialize(environment)
        );

        assertTrue(userRepository.isEmpty());
    }

    @Test
    void rejectsDuplicateAdminAndViewerUsernames()
        throws SQLException {

        Map<String, String> environment =
            new HashMap<>(ADMIN_ENV);

        environment.put(
            "VIEWER_USERNAME",
            ADMIN_USERNAME
        );

        environment.put(
            "VIEWER_PASSWORD",
            VIEWER_PASSWORD
        );

        IllegalStateException exception = assertThrows(
            IllegalStateException.class,
            () -> userBootstrap.initialize(environment)
        );

        assertEquals(
            "Admin and viewer usernames must be different",
            exception.getMessage()
        );

        assertTrue(userRepository.isEmpty());
    }

    @Test
    void authenticatesCorrectCredentials()
        throws SQLException {

        userBootstrap.initialize(ADMIN_ENV);

        AuthService authService =
            createService(CLOCK);

        LoginResult result = authService.login(
            ADMIN_USERNAME,
            ADMIN_PASSWORD
        );

        assertFalse(result.token().isBlank());

        assertEquals(
            Role.ADMIN,
            result.user().role()
        );

        assertEquals(
            ADMIN_USERNAME,
            result.user().username()
        );

        assertEquals(
            CLOCK.instant().plus(Duration.ofHours(8)),
            result.expiresAt()
        );

        assertEquals(
            result.user(),
            authService.verifyToken(result.token())
        );
    }

    @Test
    void rejectsIncorrectCredentials()
        throws SQLException {

        userBootstrap.initialize(ADMIN_ENV);

        AuthService authService =
            createService(CLOCK);

        assertUnauthorized(
            () -> authService.login(
                ADMIN_USERNAME,
                "incorrect-password"
            )
        );

        assertUnauthorized(
            () -> authService.login(
                "unknown-user",
                ADMIN_PASSWORD
            )
        );
    }

    @Test
    void rejectsExpiredToken()
        throws SQLException {

        userBootstrap.initialize(ADMIN_ENV);

        String token = createService(CLOCK)
            .login(ADMIN_USERNAME, ADMIN_PASSWORD)
            .token();

        Clock expiredClock = Clock.offset(
            CLOCK,
            Duration.ofHours(8)
        );

        AuthService expiredService =
            createService(expiredClock);

        assertUnauthorized(
            () -> expiredService.verifyToken(token)
        );
    }

    @Test
    void rejectsTamperedToken()
        throws SQLException {

        userBootstrap.initialize(ADMIN_ENV);

        AuthService authService =
            createService(CLOCK);

        String token = authService.login(
            ADMIN_USERNAME,
            ADMIN_PASSWORD
        ).token();

        String[] parts = token.split("\\.");

        String signature = parts[2];

        char replacement =
            signature.charAt(0) == 'A' ? 'B' : 'A';

        parts[2] =
            replacement + signature.substring(1);

        String tamperedToken = String.join(".", parts);

        assertUnauthorized(
            () -> authService.verifyToken(tamperedToken)
        );
    }

    private AuthService createService(Clock clock) {

        return AuthService.fromEnvironment(
            userRepository,
            passwordHasher,
            ADMIN_ENV,
            clock
        );
    }

    private void assertUnauthorized(
        Executable executable
    ) {

        AuthException exception = assertThrows(
            AuthException.class,
            executable
        );

        assertEquals(
            401,
            exception.getStatusCode()
        );

        assertEquals(
            "UNAUTHORIZED",
            exception.getCode()
        );
    }
}
