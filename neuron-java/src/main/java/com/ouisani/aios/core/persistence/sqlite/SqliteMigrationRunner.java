package com.ouisani.aios.core.persistence.sqlite;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Applies ordered migrations atomically and verifies their immutable history. */
public final class SqliteMigrationRunner {

    private static final String CREATE_MIGRATIONS_TABLE = """
            CREATE TABLE IF NOT EXISTS schema_migrations (
                version INTEGER PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                checksum TEXT NOT NULL,
                applied_at INTEGER NOT NULL
            )
            """;

    private final SqliteConnectionFactory factory;
    private final List<SqliteMigration> migrations;

    public SqliteMigrationRunner(SqliteConnectionFactory factory) {
        this(factory, SqliteBaselineMigrations.all());
    }

    public SqliteMigrationRunner(SqliteConnectionFactory factory, List<SqliteMigration> migrations) {
        this.factory = Objects.requireNonNull(factory, "SQLite connection factory must not be null");
        this.migrations = validateDefinitions(migrations);
    }

    public MigrationReport migrate() {
        return SqliteTransaction.execute(factory, this::migrateInTransaction);
    }

    public List<SqliteMigration> migrations() {
        return migrations;
    }

    private MigrationReport migrateInTransaction(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(CREATE_MIGRATIONS_TABLE);
        }

        Map<Integer, AppliedMigration> applied = loadApplied(connection);
        Set<Integer> knownVersions = new HashSet<>();
        for (SqliteMigration migration : migrations) knownVersions.add(migration.version());
        for (Integer appliedVersion : applied.keySet()) {
            if (!knownVersions.contains(appliedVersion)) {
                throw new MigrationException("database contains unknown migration version " + appliedVersion);
            }
        }

        List<Integer> newlyApplied = new ArrayList<>();
        for (SqliteMigration migration : migrations) {
            AppliedMigration history = applied.get(migration.version());
            if (history != null) {
                verifyHistory(migration, history);
                continue;
            }
            apply(migration, connection);
            recordApplied(migration, connection);
            newlyApplied.add(migration.version());
        }
        return new MigrationReport(migrations.getLast().version(), newlyApplied);
    }

    private static Map<Integer, AppliedMigration> loadApplied(Connection connection) throws SQLException {
        Map<Integer, AppliedMigration> result = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT version, name, checksum FROM schema_migrations ORDER BY version");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                result.put(rows.getInt("version"), new AppliedMigration(
                        rows.getInt("version"), rows.getString("name"), rows.getString("checksum")));
            }
        }
        return result;
    }

    private static void verifyHistory(SqliteMigration migration, AppliedMigration history) {
        if (!migration.name().equals(history.name())) {
            throw new MigrationException("migration version " + migration.version()
                    + " name mismatch: database=" + history.name()
                    + ", code=" + migration.name());
        }
        if (!migration.checksum().equals(history.checksum())) {
            throw new MigrationException("migration version " + migration.version()
                    + " checksum mismatch");
        }
    }

    private static void apply(SqliteMigration migration, Connection connection) {
        try (Statement statement = connection.createStatement()) {
            for (String sql : migration.statements()) statement.execute(sql);
        } catch (SQLException failure) {
            throw new MigrationException("migration " + migration.version() + "/"
                    + migration.name() + " failed", failure);
        }
    }

    private static void recordApplied(SqliteMigration migration, Connection connection)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO schema_migrations(version, name, checksum, applied_at) VALUES (?, ?, ?, ?)")) {
            statement.setInt(1, migration.version());
            statement.setString(2, migration.name());
            statement.setString(3, migration.checksum());
            statement.setLong(4, System.currentTimeMillis());
            statement.executeUpdate();
        }
    }

    private static List<SqliteMigration> validateDefinitions(List<SqliteMigration> values) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("at least one SQLite migration is required");
        }
        List<SqliteMigration> copy = List.copyOf(values);
        int previous = 0;
        Set<Integer> versions = new HashSet<>();
        for (SqliteMigration migration : copy) {
            Objects.requireNonNull(migration, "migration must not be null");
            if (migration.version() <= previous || !versions.add(migration.version())) {
                throw new IllegalArgumentException("migrations must have unique ascending versions");
            }
            previous = migration.version();
        }
        return copy;
    }

    private record AppliedMigration(int version, String name, String checksum) {
    }

    public record MigrationReport(int latestVersion, List<Integer> newlyAppliedVersions) {
        public MigrationReport {
            if (latestVersion <= 0) throw new IllegalArgumentException("latest version must be positive");
            newlyAppliedVersions = List.copyOf(newlyAppliedVersions == null
                    ? List.of() : newlyAppliedVersions);
        }
    }

    public static final class MigrationException extends IllegalStateException {
        public MigrationException(String message) {
            super(message);
        }

        public MigrationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
