package com.ouisani.aios.core.persistence.sqlite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;

/** Creates short-lived SQLite connections with the required safety pragmas. */
public final class SqliteConnectionFactory {

    private final SqliteDatabaseConfig config;

    public SqliteConnectionFactory(SqliteDatabaseConfig config) {
        this.config = Objects.requireNonNull(config, "SQLite config must not be null");
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("SQLite JDBC driver is unavailable", e);
        }
    }

    public SqliteDatabaseConfig config() {
        return config;
    }

    /**
     * Opens one configured connection.  The caller owns and must close it.
     * Every connection is configured independently because SQLite pragmas such
     * as foreign_keys are connection-scoped.
     */
    public Connection open() throws SQLException {
        createParentDirectory(config.databasePath());
        Connection connection = DriverManager.getConnection(config.jdbcUrl());
        try {
            configure(connection);
            return connection;
        } catch (SQLException failure) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private void configure(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=" + config.busyTimeoutMillis());
            statement.execute("PRAGMA foreign_keys=ON");
            try (ResultSet result = statement.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!result.next()
                        || !"wal".equals(result.getString(1).toLowerCase(Locale.ROOT))) {
                    throw new SQLException("SQLite WAL mode could not be enabled");
                }
            }
            assertPragma(statement, "PRAGMA busy_timeout", config.busyTimeoutMillis());
            assertPragma(statement, "PRAGMA foreign_keys", 1);
        }
    }

    private static void assertPragma(Statement statement, String query, int expected)
            throws SQLException {
        try (ResultSet result = statement.executeQuery(query)) {
            if (!result.next() || result.getInt(1) != expected) {
                throw new SQLException(query + " did not become " + expected);
            }
        }
    }

    private static void createParentDirectory(Path databasePath) throws SQLException {
        Path parent = databasePath.getParent();
        if (parent == null) return;
        try {
            Files.createDirectories(parent);
        } catch (IOException e) {
            SQLException failure = new SQLException("Cannot create SQLite parent directory: " + parent);
            failure.initCause(e);
            throw failure;
        }
    }
}
