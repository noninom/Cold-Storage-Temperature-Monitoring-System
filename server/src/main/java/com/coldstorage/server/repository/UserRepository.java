package com.coldstorage.server.repository;

import com.coldstorage.server.auth.Role;
import com.coldstorage.server.auth.User;

import java.sql.SQLException;
import java.util.Optional;

public interface UserRepository {

    Optional<Credentials> findByUsername(
        String username
    ) throws SQLException;

    Optional<User> findById(
        long id
    ) throws SQLException;

    boolean isEmpty() throws SQLException;

    boolean seedIfEmpty(
        NewUser admin,
        Optional<NewUser> viewer
    ) throws SQLException;

    record Credentials(
        User user,
        String passwordHash
    ) {
        @Override
        public String toString() {
            return "Credentials[passwordHash=REDACTED]";
        }
    }

    record NewUser(
        String username,
        String passwordHash,
        Role role
    ) {
        @Override
        public String toString() {
            return "NewUser[passwordHash=REDACTED]";
        }
    }
}
