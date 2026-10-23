package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryIndexProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;

/**
 * Durable local index projection.  It stores searchable metadata and
 * references only; body content and vector payloads remain outside SQLite.
 */
public final class SqliteMemoryIndexProvider implements MemoryIndexProvider {

    private final SqliteConnectionFactory database;
    private final Clock clock;

    public SqliteMemoryIndexProvider(SqliteConnectionFactory database) {
        this(database, Clock.systemUTC());
    }

    public SqliteMemoryIndexProvider(SqliteConnectionFactory database, Clock clock) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.clock = Objects.requireNonNull(clock, "memory index clock must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    @Override
    public String providerName() {
        return "sqlite-memory-index";
    }

    @Override
    public void upsert(MemoryRecord record) {
        Objects.requireNonNull(record, "memory record must not be null");
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO memory_index_facts(
                        organization_id, memory_id, version, scope, owner_id, subject_id,
                        source_refs_json, content_ref, summary, classification, status,
                        expires_at, indexed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(organization_id, memory_id, version) DO UPDATE SET
                        scope=excluded.scope, owner_id=excluded.owner_id,
                        subject_id=excluded.subject_id, source_refs_json=excluded.source_refs_json,
                        content_ref=excluded.content_ref, summary=excluded.summary,
                        classification=excluded.classification, status=excluded.status,
                        expires_at=excluded.expires_at, indexed_at=excluded.indexed_at
                    """)) {
                statement.setString(1, record.organizationId().value());
                statement.setString(2, record.memoryId().value());
                statement.setLong(3, record.version());
                statement.setString(4, record.scope().name());
                nullable(statement, 5, record.ownerId());
                nullable(statement, 6, record.subjectId());
                statement.setString(7, refsJson(record));
                statement.setString(8, record.contentRef());
                statement.setString(9, record.summary());
                statement.setString(10, record.classification());
                statement.setString(11, record.status().name());
                if (record.expiresAt() == null) statement.setNull(12, java.sql.Types.BIGINT);
                else statement.setLong(12, record.expiresAt().toEpochMilli());
                statement.setLong(13, clock.millis());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new IllegalStateException("memory index upsert failed", failure);
            }
            return null;
        });
    }

    @Override
    public void remove(MemoryRecord record) {
        Objects.requireNonNull(record, "memory record must not be null");
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    DELETE FROM memory_index_facts
                     WHERE organization_id = ? AND memory_id = ? AND version = ?
                    """)) {
                statement.setString(1, record.organizationId().value());
                statement.setString(2, record.memoryId().value());
                statement.setLong(3, record.version());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new IllegalStateException("memory index remove failed", failure);
            }
            return null;
        });
    }

    public long count(StableId organizationId) {
        Objects.requireNonNull(organizationId, "memory organization id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM memory_index_facts WHERE organization_id = ?")) {
                statement.setString(1, organizationId.value());
                try (var rows = statement.executeQuery()) {
                    return rows.next() ? rows.getLong(1) : 0L;
                }
            }
        });
    }

    private static String refsJson(MemoryRecord record) {
        JsonArray values = new JsonArray();
        record.sourceRefs().forEach(value -> values.add(value.value()));
        return values.toString();
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }
}
