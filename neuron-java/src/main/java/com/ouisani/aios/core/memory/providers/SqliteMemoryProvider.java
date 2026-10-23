package com.ouisani.aios.core.memory.providers;

import com.ouisani.aios.core.config.AiosPaths;
import com.ouisani.aios.core.memory.MemoryLayer;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Durable local memory provider backed by one SQLite database file. */
public final class SqliteMemoryProvider implements PersistentMemoryProvider {

    private static final Logger log = LoggerFactory.getLogger(SqliteMemoryProvider.class);
    private static final String LAST_WRITE_KEY = "last_write_at";
    private static final String LAST_WRITE_STATUS_KEY = "last_write_status";
    private static final String LAST_WRITE_ERROR_KEY = "last_write_error";

    private final Path databasePath;
    private final SqliteConnectionFactory connectionFactory;
    private volatile String lastWriteStatus = "NEVER";
    private volatile String lastWriteError;

    public SqliteMemoryProvider() {
        this(Path.of(AiosPaths.memoryDatabasePath()));
    }

    public SqliteMemoryProvider(Path databasePath) {
        try {
            this.databasePath = databasePath.toAbsolutePath().normalize();
            Path parent = this.databasePath.getParent();
            if (parent != null) Files.createDirectories(parent);
            this.connectionFactory = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(this.databasePath));
            initializeSchema();
            lastWriteStatus = readState(LAST_WRITE_STATUS_KEY, "NEVER");
            if ("NEVER".equals(lastWriteStatus) && lastWriteAt() > 0L) lastWriteStatus = "SUCCESS";
            String restoredError = readState(LAST_WRITE_ERROR_KEY, "");
            lastWriteError = restoredError.isBlank() ? null : restoredError;
            log.info("[SQLiteMemory] durable provider ready: {}", this.databasePath);
        } catch (Exception e) {
            throw new IllegalStateException("cannot initialize SQLite memory provider: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized boolean store(String agentId, MemoryRecord record) {
        if (agentId == null || agentId.isBlank() || record == null
                || record.content() == null || record.content().isBlank()) return false;
        String key = record.key();
        boolean legacy = key == null || key.isBlank();
        if (legacy) key = "legacy:" + record.timestamp() + ":" + UUID.randomUUID();
        long version = Math.max(1L, record.version());
        long now = System.currentTimeMillis();
        String sql = """
                INSERT INTO memory_records
                    (agent_id, memory_key, version, content, source, timestamp,
                     confidence, domain, layer, legacy, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(agent_id, memory_key, version) DO UPDATE SET
                    content=excluded.content, source=excluded.source,
                    timestamp=excluded.timestamp, confidence=excluded.confidence,
                    domain=excluded.domain, layer=excluded.layer,
                    legacy=excluded.legacy, updated_at=excluded.updated_at
                """;
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, agentId.trim());
            statement.setString(2, key);
            statement.setLong(3, version);
            statement.setString(4, record.content());
            statement.setString(5, record.source());
            statement.setLong(6, record.timestamp());
            statement.setDouble(7, record.confidence());
            statement.setString(8, safeDomain(record.domain()).name());
            statement.setString(9, record.layer().name());
            statement.setInt(10, legacy ? 1 : 0);
            statement.setLong(11, now);
            statement.executeUpdate();
            recordSuccess(connection, now);
            return true;
        } catch (SQLException e) {
            recordFailure(e);
            log.error("[SQLiteMemory] store failed: agent={}, key={}, error={}", agentId, key, e.getMessage());
            return false;
        }
    }

    @Override
    public synchronized String retrieve(String agentId, String query) {
        if (agentId == null || agentId.isBlank() || query == null || query.isBlank()) return "";
        String[] terms = query.toLowerCase(Locale.ROOT).split("\\s+");
        StringBuilder result = new StringBuilder();
        for (MemoryRecord record : currentRecords(agentId)) {
            String content = record.content() == null ? "" : record.content();
            String lower = content.toLowerCase(Locale.ROOT);
            for (String term : terms) {
                if (!term.isBlank() && lower.contains(term)) {
                    if (!result.isEmpty()) result.append('\n');
                    result.append(content);
                    break;
                }
            }
        }
        return result.toString();
    }

    @Override
    public synchronized void clear(String agentId) {
        if (agentId == null || agentId.isBlank()) return;
        mutate("DELETE FROM memory_records WHERE agent_id = ?", agentId, null);
    }

    @Override
    public synchronized boolean deleteKey(String agentId, String key) {
        if (agentId == null || agentId.isBlank() || key == null || key.isBlank()) return false;
        return mutate("DELETE FROM memory_records WHERE agent_id = ? AND memory_key = ?", agentId, key) > 0;
    }

    @Override
    public synchronized Map<String, List<MemoryRecord>> loadAllRecords() {
        String sql = """
                SELECT agent_id, memory_key, content, source, timestamp,
                       confidence, domain, layer, version
                FROM memory_records
                WHERE legacy = 0
                ORDER BY agent_id, memory_key, version, timestamp
                """;
        Map<String, List<MemoryRecord>> result = new LinkedHashMap<>();
        try (Connection connection = open();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                String agentId = rows.getString("agent_id");
                result.computeIfAbsent(agentId, ignored -> new ArrayList<>()).add(readRecord(rows));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot restore SQLite memories: " + e.getMessage(), e);
        }
        return result;
    }

    @Override
    public synchronized long currentRecordCount() {
        String sql = """
                SELECT COUNT(*) AS count FROM (
                    SELECT agent_id, memory_key FROM memory_records
                    WHERE legacy = 0 GROUP BY agent_id, memory_key
                )
                """;
        try (Connection connection = open();
             Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(sql)) {
            return row.next() ? row.getLong("count") : 0L;
        } catch (SQLException e) {
            log.warn("[SQLiteMemory] count failed: {}", e.getMessage());
            return 0L;
        }
    }

    @Override
    public synchronized long lastWriteAt() {
        try { return Long.parseLong(readState(LAST_WRITE_KEY, "0")); }
        catch (NumberFormatException ignored) { return 0L; }
    }

    @Override
    public String lastWriteStatus() {
        return lastWriteStatus;
    }

    @Override
    public String lastWriteError() {
        return lastWriteError;
    }

    @Override
    public String storageLocation() {
        return databasePath.toString();
    }

    @Override
    public String providerName() {
        return "SQLite";
    }

    private List<MemoryRecord> currentRecords(String agentId) {
        String sql = """
                SELECT r.memory_key, r.content, r.source, r.timestamp,
                       r.confidence, r.domain, r.layer, r.version
                FROM memory_records r
                JOIN (
                    SELECT memory_key, MAX(version) AS max_version
                    FROM memory_records WHERE agent_id = ? GROUP BY memory_key
                ) latest ON latest.memory_key = r.memory_key AND latest.max_version = r.version
                WHERE r.agent_id = ?
                ORDER BY r.timestamp DESC
                """;
        List<MemoryRecord> result = new ArrayList<>();
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, agentId);
            statement.setString(2, agentId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(readRecord(rows));
            }
        } catch (SQLException e) {
            log.warn("[SQLiteMemory] retrieve failed: agent={}, error={}", agentId, e.getMessage());
        }
        return result;
    }

    private int mutate(String sql, String agentId, String key) {
        long now = System.currentTimeMillis();
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, agentId);
            if (key != null) statement.setString(2, key);
            int changed = statement.executeUpdate();
            if (changed > 0) recordSuccess(connection, now);
            return changed;
        } catch (SQLException e) {
            recordFailure(e);
            log.error("[SQLiteMemory] mutation failed: {}", e.getMessage());
            return 0;
        }
    }

    private Connection open() throws SQLException {
        return connectionFactory.open();
    }

    private void initializeSchema() throws SQLException {
        try (Connection connection = open(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS memory_records (
                        agent_id TEXT NOT NULL,
                        memory_key TEXT NOT NULL,
                        version INTEGER NOT NULL,
                        content TEXT NOT NULL,
                        source TEXT,
                        timestamp INTEGER NOT NULL,
                        confidence REAL NOT NULL,
                        domain TEXT NOT NULL,
                        layer TEXT NOT NULL,
                        legacy INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY (agent_id, memory_key, version)
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_memory_agent ON memory_records(agent_id)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_memory_updated ON memory_records(updated_at)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS memory_state (
                        state_key TEXT PRIMARY KEY,
                        state_value TEXT NOT NULL
                    )
                    """);
        }
    }

    private void writeState(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO memory_state(state_key, state_value) VALUES(?, ?)
                ON CONFLICT(state_key) DO UPDATE SET state_value=excluded.state_value
                """)) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.executeUpdate();
        }
    }

    private String readState(String key, String fallback) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT state_value FROM memory_state WHERE state_key = ?")) {
            statement.setString(1, key);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? row.getString(1) : fallback;
            }
        } catch (SQLException e) {
            return fallback;
        }
    }

    private void recordSuccess(Connection connection, long now) throws SQLException {
        writeState(connection, LAST_WRITE_KEY, Long.toString(now));
        writeState(connection, LAST_WRITE_STATUS_KEY, "SUCCESS");
        writeState(connection, LAST_WRITE_ERROR_KEY, "");
        lastWriteStatus = "SUCCESS";
        lastWriteError = null;
    }

    private void recordFailure(SQLException error) {
        lastWriteStatus = "FAILED";
        lastWriteError = error.getMessage();
        try (Connection connection = open()) {
            writeState(connection, LAST_WRITE_STATUS_KEY, "FAILED");
            writeState(connection, LAST_WRITE_ERROR_KEY,
                    lastWriteError == null ? "unknown SQLite error" : lastWriteError);
        } catch (SQLException ignored) {
            // The database may be unavailable; the in-process status still exposes the failure.
        }
    }

    private static MemoryRecord readRecord(ResultSet row) throws SQLException {
        return new MemoryRecord(
                row.getString("memory_key"), row.getString("content"), row.getString("source"),
                row.getLong("timestamp"), row.getDouble("confidence"),
                parseDomain(row.getString("domain")), parseLayer(row.getString("layer")),
                row.getLong("version"));
    }

    private static MemoryDomain safeDomain(MemoryDomain value) {
        return value == null ? MemoryDomain.AGENT : value;
    }

    private static MemoryDomain parseDomain(String value) {
        try { return MemoryDomain.valueOf(value); }
        catch (Exception ignored) { return MemoryDomain.AGENT; }
    }

    private static MemoryLayer parseLayer(String value) {
        try { return MemoryLayer.valueOf(value); }
        catch (Exception ignored) { return MemoryLayer.L1; }
    }
}
