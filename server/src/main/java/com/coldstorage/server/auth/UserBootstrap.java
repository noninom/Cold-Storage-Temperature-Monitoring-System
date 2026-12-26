package com.coldstorage.server.auth;

import com.coldstorage.server.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;

public final class UserBootstrap {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(UserBootstrap.class);

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;

    public UserBootstrap(
        UserRepository userRepository,
        PasswordHasher passwordHasher
    ) {

        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
    }

    public void initialize(
        Map<String, String> environment
    ) throws SQLException {

        if (!userRepository.isEmpty()) {

            LOGGER.info(
                "User initialization skipped: users table is not empty"
            );

            return;
        }

        UserRepository.NewUser admin = createUser(
            environment.get("ADMIN_USERNAME"),
            environment.get("ADMIN_PASSWORD"),
            Role.ADMIN,
            "ADMIN"
        );

        String viewerUsername =
            environment.get("VIEWER_USERNAME");

        String viewerPassword =
            environment.get("VIEWER_PASSWORD");

        Optional<UserRepository.NewUser> viewer =
            Optional.empty();

        if (isProvided(viewerUsername)
            || isProvided(viewerPassword)) {

            if (!isProvided(viewerUsername)
                || !isProvided(viewerPassword)) {

                throw new IllegalStateException(
                    "VIEWER_USERNAME and VIEWER_PASSWORD "
                        + "must be provided together"
                );
            }

            if (admin.username().equals(viewerUsername)) {

                throw new IllegalStateException(
                    "Admin and viewer usernames must be different"
                );
            }

            viewer = Optional.of(
                createUser(
                    viewerUsername,
                    viewerPassword,
                    Role.VIEWER,
                    "VIEWER"
                )
            );
        }

        boolean created = userRepository.seedIfEmpty(
            admin,
            viewer
        );

        if (created) {

            LOGGER.info(
                "Initial dashboard users created; viewer configured: {}",
                viewer.isPresent()
            );
        }
    }

    private UserRepository.NewUser createUser(
        String username,
        String password,
        Role role,
        String prefix
    ) {

        if (!isProvided(username)) {

            throw new IllegalStateException(
                prefix + "_USERNAME is required"
            );
        }

        if (username.codePointCount(
            0, username.length()
        ) > 50) {

            throw new IllegalStateException(
                prefix + "_USERNAME must not exceed 50 characters"
            );
        }

        if (!isProvided(password)) {

            throw new IllegalStateException(
                prefix + "_PASSWORD is required"
            );
        }

        String passwordHash;

        try {

            passwordHash = passwordHasher.hash(password);

        } catch (IllegalArgumentException e) {

            throw new IllegalStateException(
                prefix + "_PASSWORD is invalid for BCrypt"
            );
        }

        return new UserRepository.NewUser(
            username,
            passwordHash,
            role
        );
    }

    private boolean isProvided(String value) {

        return value != null && !value.isBlank();
    }
}
