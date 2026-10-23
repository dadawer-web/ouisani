package com.ouisani.aios.core.persistence.sqlite;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SqliteMigrationRunnerTest extends SqliteRepositoryTestBase {

    @Test
    void emptyDatabaseUpgradesToOnlyTheBaselineTables() throws Exception {
        SqliteConnectionFactory emptyFactory = factory("empty.sqlite3");
        SqliteMigrationRunner runner = new SqliteMigrationRunner(emptyFactory);
        assertEquals(List.of(1, 2, 3), runner.migrate().newlyAppliedVersions());
        Set<String> tables = tableNames(emptyFactory);
        assertEquals(Set.of("schema_migrations", "database_metadata",
                "timeline_events", "transactional_outbox"), tables);
        assertFalse(tables.contains("memory_records"));
        assertFalse(tables.contains("memory_state"));
        assertEquals(List.of(), new SqliteMigrationRunner(emptyFactory).migrate()
                .newlyAppliedVersions());
    }

    @Test
    void connectionEnablesRequiredPragmasAndTransactionHelperRollsBack() throws Exception {
        try (Connection connection = factory.open(); Statement statement = connection.createStatement()) {
            assertEquals(1, pragmaInt(statement, "PRAGMA foreign_keys"));
            assertEquals(5_000, pragmaInt(statement, "PRAGMA busy_timeout"));
            assertEquals("wal", pragmaText(statement, "PRAGMA journal_mode").toLowerCase());
        }

        SqliteTransaction.execute(factory, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO database_metadata(metadata_key, metadata_value, updated_at) VALUES (?, ?, ?)")) {
                statement.setString(1, "committed_key");
                statement.setString(2, "committed");
                statement.setLong(3, 1L);
                statement.executeUpdate();
            }
            return null;
        });
        assertEquals("committed", metadataValue("committed_key"));

        assertThrows(IllegalStateException.class, () -> SqliteTransaction.execute(factory, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO database_metadata(metadata_key, metadata_value, updated_at) VALUES (?, ?, ?)")) {
                statement.setString(1, "rolled_back_key");
                statement.setString(2, "must_not_commit");
                statement.setLong(3, 2L);
                statement.executeUpdate();
            }
            throw new IllegalStateException("test rollback");
        }));
        assertNull(metadataValue("rolled_back_key"));
    }

    @Test
    void rerunningMigrationsDoesNotChangeExistingRows() throws Exception {
        insertTimelineEvent("event-1", "run-1", 1L);
        insertOutbox("outbox-1", "event-1");
        assertEquals(List.of(), new SqliteMigrationRunner(factory).migrate()
                .newlyAppliedVersions());
        assertEquals(1L, count("timeline_events"));
        assertEquals(1L, count("transactional_outbox"));
        assertEquals(3L, count("schema_migrations"));
    }

    @Test
    void foreignKeyAndUniqueConstraintsAreEnforced() throws Exception {
        try (Connection connection = factory.open()) {
            assertThrows(SQLException.class, () -> insertOutbox(connection, "orphan-outbox", "missing-event"));
            insertTimelineEvent(connection, "event-unique", "run-unique", 1L);
            insertOutbox(connection, "outbox-unique", "event-unique");
            assertThrows(SQLException.class,
                    () -> insertTimelineEvent(connection, "event-unique", "run-other", 1L));
            assertThrows(SQLException.class,
                    () -> insertOutbox(connection, "outbox-other", "event-unique"));
            assertThrows(SQLException.class,
                    () -> insertTimelineEvent(connection, "event-other", "run-unique", 1L));
        }
    }

    @Test
    void failedMiddleMigrationRollsBackBootstrapAndEarlierMigrations() throws Exception {
        SqliteConnectionFactory failureFactory = factory("failure.sqlite3");
        List<SqliteMigration> failing = List.of(
                new SqliteMigration(1, "first_table", List.of(
                        "CREATE TABLE first_table(id TEXT PRIMARY KEY)")),
                new SqliteMigration(2, "middle_table", List.of(
                        "CREATE TABLE middle_table(id TEXT PRIMARY KEY)",
                        "THIS IS NOT VALID SQL")),
                new SqliteMigration(3, "last_table", List.of(
                        "CREATE TABLE last_table(id TEXT PRIMARY KEY)")));

        assertThrows(SqliteMigrationRunner.MigrationException.class,
                () -> new SqliteMigrationRunner(failureFactory, failing).migrate());
        try (Connection connection = failureFactory.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM sqlite_master WHERE type='table' "
                             + "AND name IN ('schema_migrations', 'first_table', 'middle_table', 'last_table')")) {
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(0L, rows.getLong(1));
            }
        }
    }

    @Test
    void migrationNameAndChecksumChangesAreRejected() {
        List<SqliteMigration> nameChanged = new ArrayList<>(SqliteBaselineMigrations.all());
        nameChanged.set(0, new SqliteMigration(1, "database_metadata_changed",
                nameChanged.get(0).statements()));
        assertTrue(assertThrows(SqliteMigrationRunner.MigrationException.class,
                () -> new SqliteMigrationRunner(factory, nameChanged).migrate())
                .getMessage().contains("name mismatch"));

        List<SqliteMigration> checksumChanged = new ArrayList<>(SqliteBaselineMigrations.all());
        checksumChanged.set(0, new SqliteMigration(1, "database_metadata",
                List.of("CREATE TABLE database_metadata(metadata_key TEXT PRIMARY KEY)")));
        assertTrue(assertThrows(SqliteMigrationRunner.MigrationException.class,
                () -> new SqliteMigrationRunner(factory, checksumChanged).migrate())
                .getMessage().contains("checksum mismatch"));
    }

    private Set<String> tableNames(SqliteConnectionFactory databaseFactory) throws SQLException {
        Set<String> result = new HashSet<>();
        try (Connection connection = databaseFactory.open();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            while (rows.next()) result.add(rows.getString(1));
        }
        return result;
    }

    private long count(String table) throws SQLException {
        try (Connection connection = factory.open();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM " + table);
             ResultSet rows = statement.executeQuery()) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private String metadataValue(String key) throws SQLException {
        try (Connection connection = factory.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT metadata_value FROM database_metadata WHERE metadata_key=?")) {
            statement.setString(1, key);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private void insertTimelineEvent(String eventId, String runId, long sequence) throws SQLException {
        try (Connection connection = factory.open()) {
            insertTimelineEvent(connection, eventId, runId, sequence);
        }
    }

    private static void insertTimelineEvent(Connection connection, String eventId,
                                            String runId, long sequence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO timeline_events(
                    event_id, schema_version, event_type, sequence, event_timestamp,
                    run_id, payload_json, created_at)
                VALUES (?, '1.0', 'RUN_STARTED', ?, 1, ?, '{}', 1)
                """)) {
            statement.setString(1, eventId);
            statement.setLong(2, sequence);
            statement.setString(3, runId);
            statement.executeUpdate();
        }
    }

    private void insertOutbox(String outboxId, String eventId) throws SQLException {
        try (Connection connection = factory.open()) {
            insertOutbox(connection, outboxId, eventId);
        }
    }

    private static void insertOutbox(Connection connection, String outboxId, String eventId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(outbox_id, event_id, channel, payload_json, created_at)
                VALUES (?, ?, 'test.channel', '{}', 1)
                """)) {
            statement.setString(1, outboxId);
            statement.setString(2, eventId);
            statement.executeUpdate();
        }
    }

    private static int pragmaInt(Statement statement, String sql) throws SQLException {
        try (ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private static String pragmaText(Statement statement, String sql) throws SQLException {
        try (ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }
}
