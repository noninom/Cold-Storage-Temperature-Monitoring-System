package com.coldstorage.server.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.coldstorage.server.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;

public final class AuthService {

    private static final String ISSUER = "coldstorage";

    private static final Duration TOKEN_LIFETIME =
        Duration.ofHours(8);

    private static final String DUMMY_PASSWORD_HASH =
        new PasswordHasher().hash("coldstorage-auth-dummy");

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final Algorithm algorithm;
    private final JWTVerifier verifier;
    private final Clock clock;

    public AuthService(
        UserRepository userRepository,
        PasswordHasher passwordHasher,
        String jwtSecret,
        Clock clock
    ) {

        if (jwtSecret == null || jwtSecret.isBlank()) {

            throw new IllegalStateException(
                "JWT_SECRET is required"
            );
        }

        if (jwtSecret.getBytes(
            StandardCharsets.UTF_8
        ).length < 32) {

            throw new IllegalStateException(
                "JWT_SECRET must be at least 32 bytes"
            );
        }

        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.clock = clock;

        this.algorithm = Algorithm.HMAC256(jwtSecret);

        JWTVerifier.BaseVerification verification =
            (JWTVerifier.BaseVerification)
                JWT.require(algorithm);

        verification.withIssuer(ISSUER);
        verification.withClaimPresence("sub");
        verification.withClaimPresence("username");
        verification.withClaimPresence("role");
        verification.withClaimPresence("iat");
        verification.withClaimPresence("exp");

        this.verifier = verification.build(clock);
    }

    public static AuthService fromEnvironment(
        UserRepository userRepository,
        PasswordHasher passwordHasher,
        Map<String, String> environment,
        Clock clock
    ) {

        return new AuthService(
            userRepository,
            passwordHasher,
            environment.get("JWT_SECRET"),
            clock
        );
    }

    public LoginResult login(
        String username,
        String password
    ) {

        if (username == null
            || username.isBlank()
            || password == null
            || password.isBlank()) {

            throw AuthException.validationError();
        }

        try {

            Optional<UserRepository.Credentials> credentials =
                userRepository.findByUsername(username);

            String passwordHash = credentials
                .map(UserRepository.Credentials::passwordHash)
                .orElse(DUMMY_PASSWORD_HASH);

            boolean passwordMatches =
                passwordHasher.matches(
                    password,
                    passwordHash
                );

            if (credentials.isEmpty()
                || !passwordMatches) {

                throw AuthException.unauthorized();
            }

            User user = credentials.orElseThrow().user();

            Instant issuedAt = clock.instant()
                .truncatedTo(ChronoUnit.SECONDS);

            Instant expiresAt =
                issuedAt.plus(TOKEN_LIFETIME);

            String token = JWT.create()
                .withIssuer(ISSUER)
                .withSubject(Long.toString(user.id()))
                .withClaim("username", user.username())
                .withClaim("role", user.role().name())
                .withIssuedAt(issuedAt)
                .withExpiresAt(expiresAt)
                .sign(algorithm);

            return new LoginResult(
                token,
                expiresAt,
                user
            );

        } catch (SQLException e) {

            throw AuthException.internalError(e);
        }
    }

    public User verifyToken(String token) {

        if (token == null || token.isBlank()) {

            throw AuthException.unauthorized();
        }

        long userId;
        String tokenUsername;
        String tokenRole;

        try {

            DecodedJWT decoded = verifier.verify(token);

            userId = Long.parseLong(
                decoded.getSubject()
            );

            tokenUsername =
                decoded.getClaim("username").asString();

            tokenRole =
                decoded.getClaim("role").asString();

            if (userId <= 0
                || tokenUsername == null
                || tokenUsername.isBlank()
                || decoded.getExpiresAtAsInstant() == null
                || decoded.getIssuedAtAsInstant() == null) {

                throw AuthException.unauthorized();
            }

            if (!Role.ADMIN.name().equals(tokenRole)
                && !Role.VIEWER.name().equals(tokenRole)) {

                throw AuthException.unauthorized();
            }

        } catch (
            JWTVerificationException |
            IllegalArgumentException e
        ) {

            throw AuthException.unauthorized();
        }

        try {

            User user = userRepository.findById(userId)
                .orElseThrow(AuthException::unauthorized);

            if (!user.role().name().equals(tokenRole)
                || !user.username().equals(tokenUsername)) {

                throw AuthException.unauthorized();
            }

            return user;

        } catch (SQLException e) {

            throw AuthException.internalError(e);
        }
    }

    public void requireAdmin(User user) {

        if (user == null) {

            throw AuthException.unauthorized();
        }

        if (user.role() != Role.ADMIN) {

            throw AuthException.forbidden();
        }
    }
}
