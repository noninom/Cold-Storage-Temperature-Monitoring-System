package com.coldstorage.server.repository;

import com.coldstorage.server.auth.Role;
import com.coldstorage.server.auth.User;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;

public final class JdbcUserRepository implements UserRepository {

    private final DataSource dataSource;

    public JdbcUserRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Optional<Credentials> findByUsername(
        String username
    ) throws SQLException {

        String sql = """
            SELECT id, username, password_hash, role
            FROM users
            WHERE username = ?
            """;

        try (
            Connection connection = dataSource.getConnection();
            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, username);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    return Optional.empty();
                }

                return Optional.of(
                    new Credentials(
                        mapUser(result),
                        result.getString("password_hash")
                    )
                );
            }
        }
    }

    @Override
    public Optional<User> findById(
        long id
    ) throws SQLException {

        String sql = """
            SELECT id, username, role
            FROM users
            WHERE id = ?
            """;

        try (
            Connection connection = dataSource.getConnection();
            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setLong(1, id);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    return Optional.empty();
                }

                return Optional.of(mapUser(result));
            }
        }
    }

    @Override
    public boolean isEmpty() throws SQLException {

        try (Connection connection = dataSource.getConnection()) {
            return isEmpty(connection);
        }
    }

    private boolean isEmpty(
        Connection connection
    ) throws SQLException {

        String sql = """
            SELECT NOT EXISTS (SELECT 1 FROM users)
            """;

        try (
            PreparedStatement statement =
                connection.prepareStatement(sql);
            ResultSet result = statement.executeQuery()
        ) {

            result.next();

            return result.getBoolean(1);
        }
    }

    @Override
    public boolean seedIfEmpty(
        NewUser admin,
        Optional<NewUser> viewer
    ) throws SQLException {

        try (Connection connection = dataSource.getConnection()) {

            connection.setAutoCommit(false);

            try {

                try (Statement statement = connection.createStatement()) {
                    statement.execute(
                        "LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE"
                    );
                }

                if (!isEmpty(connection)) {
                    connection.commit();
                    return false;
                }

                insertUser(connection, admin);

                if (viewer.isPresent()) {
                    insertUser(connection, viewer.get());
                }

                connection.commit();

                return true;

            } catch (SQLException | RuntimeException e) {

                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }

                throw e;
            }
        }
    }

    private void insertUser(
        Connection connection,
        NewUser user
    ) throws SQLException {

        String sql = """
            INSERT INTO users (
                username,
                password_hash,
                role
            )
            VALUES (?, ?, ?)
            """;

        try (
            PreparedStatement statement =
                connection.prepareStatement(sql)
        ) {

            statement.setString(1, user.username());
            statement.setString(2, user.passwordHash());
            statement.setString(3, user.role().name());

            statement.executeUpdate();
        }
    }

    private User mapUser(
        ResultSet result
    ) throws SQLException {

        return new User(
            result.getLong("id"),
            result.getString("username"),
            Role.valueOf(result.getString("role"))
        );
    }
}
