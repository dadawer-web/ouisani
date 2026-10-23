package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryResolutionTask;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryStatus;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable metadata source of truth for governed memory.
 *
 * <p>This repository never stores a body or vector.  The old
 * {@code VersionedMemoryStore}/{@code SqliteMemoryProvider} remains a
 * compatibility projection; this table is the only source for organization
 * scope, lifecycle, provenance and version decisions.</p>
 */
public final class MemoryMetadataRepository {

    private final SqliteConnectionFactory database;
    private final String contentProviderName;
    private final String indexProviderName;

    public MemoryMetadataRepository(SqliteConnectionFactory database) {
        this(database, "injected-content-provider", "injected-index-provider");
    }

    public MemoryMetadataRepository(SqliteConnectionFactory database, String contentProviderName,
                                    String indexProviderName) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.contentProviderName = requiredProviderName(contentProviderName, "content provider");
        this.indexProviderName = requiredProviderName(indexProviderName, "index provider");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /**
     * Inserts a candidate or explicit successor.  When {@code conflictWith}
     * is present both versions are retained and the current version is marked
     * CONFLICTED in the same transaction as the resolution task and audit.
     */
    public MemoryRecord insert(MemoryRecord record, MemoryRecord conflictWith,
                               MemoryResolutionTask resolutionTask, MemoryAudit audit) {
        Objects.requireNonNull(record, "memory record must not be null");
        return SqliteTransaction.execute(database, connection -> {
            if (conflictWith != null) {
                updateStatus(connection, conflictWith, MemoryStatus.CONFLICTED);
            }
            insertRecord(connection, record);
            if (resolutionTask != null) insertResolutionTask(connection, resolutionTask);
            if (audit != null) insertAudit(connection, audit);
            return record;
        });
    }

    /** Insert an explicit successor and close its predecessor atomically. */
    public MemoryRecord insertSuccessor(MemoryRecord record, MemoryRecord predecessor,
                                        MemoryStatus predecessorStatus,
                                        MemoryResolutionTask resolutionTask,
                                        MemoryAudit audit) {
        Objects.requireNonNull(record, "memory record must not be null");
        Objects.requireNonNull(predecessor, "memory predecessor must not be null");
        Objects.requireNonNull(predecessorStatus, "memory predecessor status must not be null");
        return SqliteTransaction.execute(database, connection -> {
            updateStatus(connection, predecessor, predecessorStatus);
            insertRecord(connection, record);
            if (resolutionTask != null) insertResolutionTask(connection, resolutionTask);
            if (audit != null) insertAudit(connection, audit);
            return record;
        });
    }

    /** Insert one audit-only event for an existing version. */
    public void audit(MemoryAudit audit) {
        Objects.requireNonNull(audit, "memory audit must not be null");
        SqliteTransaction.execute(database, connection -> {
            insertAudit(connection, audit);
            return null;
        });
    }

    public Optional<MemoryRecord> findCurrent(StableId organizationId, StableId memoryId) {
        requireScope(organizationId, memoryId);
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findCurrent(connection, organizationId, memoryId)));
    }

    /** Read a specific version in an organization scope. */
    public Optional<MemoryRecord> find(StableId organizationId, StableId memoryId, long version) {
        requireScope(organizationId, memoryId);
        if (version < 1) throw new IllegalArgumentException("memory version must be positive");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(find(connection, organizationId, memoryId, version)));
    }

    /** Used only to distinguish a scope denial from a not-found response. */
    public Optional<MemoryRecord> findAny(StableId memoryId) {
        Objects.requireNonNull(memoryId, "memory id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findAny(connection, memoryId)));
    }

    public List<MemoryRecord> listCurrent(StableId organizationId, String classification) {
        Objects.requireNonNull(organizationId, "memory organization id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            String sql = classification == null || classification.isBlank()
                    ? """
                      SELECT r.* FROM governed_memory_records r
                       WHERE r.organization_id = ?
                         AND r.version = (SELECT MAX(latest.version)
                                            FROM governed_memory_records latest
                                           WHERE latest.organization_id = r.organization_id
                                             AND latest.memory_id = r.memory_id)
                         AND r.status IN ('CANDIDATE', 'ACTIVE', 'CONFLICTED')
                       ORDER BY r.created_at DESC, r.memory_id ASC
                      """
                    : """
                      SELECT r.* FROM governed_memory_records r
                       WHERE r.organization_id = ? AND r.classification = ?
                         AND r.version = (SELECT MAX(latest.version)
                                            FROM governed_memory_records latest
                                           WHERE latest.organization_id = r.organization_id
                                             AND latest.memory_id = r.memory_id)
                         AND r.status IN ('CANDIDATE', 'ACTIVE', 'CONFLICTED')
                       ORDER BY r.created_at DESC, r.memory_id ASC
                      """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, organizationId.value());
                if (classification != null && !classification.isBlank()) {
                    statement.setString(2, classification);
                }
                try (ResultSet rows = statement.executeQuery()) {
                    List<MemoryRecord> result = new ArrayList<>();
                    while (rows.next()) result.add(readRecord(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    public List<MemoryRecord> history(StableId organizationId, StableId memoryId) {
        requireScope(organizationId, memoryId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT * FROM governed_memory_records WHERE organization_id = ?"
                            + " AND memory_id = ? ORDER BY version ASC")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, memoryId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    List<MemoryRecord> result = new ArrayList<>();
                    while (rows.next()) result.add(readRecord(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    public List<MemoryResolutionTask> openResolutionTasks(StableId organizationId) {
        Objects.requireNonNull(organizationId, "memory organization id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT task_id, organization_id, memory_id, left_version, right_version,
                           status, created_at, resolved_by, selected_version
                      FROM memory_resolution_tasks
                     WHERE organization_id = ? AND status = 'OPEN'
                     ORDER BY created_at ASC, task_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    List<MemoryResolutionTask> result = new ArrayList<>();
                    while (rows.next()) result.add(readTask(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    /**
     * Promotes a candidate by CAS on its current version and writes the
     * successor plus audit in one transaction.  The old row remains in the
     * history and becomes SUPERSEDED.
     */
    public MemoryRecord promote(MemoryRecord candidate, MemoryRecord promoted,
                                MemoryAudit audit) {
        Objects.requireNonNull(candidate, "candidate must not be null");
        Objects.requireNonNull(promoted, "promoted memory must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE governed_memory_records
                       SET status = 'SUPERSEDED'
                     WHERE organization_id = ? AND memory_id = ? AND version = ?
                       AND status = 'CANDIDATE'
                    """)) {
                statement.setString(1, candidate.organizationId().value());
                statement.setString(2, candidate.memoryId().value());
                statement.setLong(3, candidate.version());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MEMORY_PROMOTION_CONFLICT",
                            "memory candidate changed before promotion");
                }
            }
            insertRecord(connection, promoted);
            if (audit != null) insertAudit(connection, audit);
            return promoted;
        });
    }

    /** Mark a version as waiting for body/index deletion. */
    public MemoryRecord markTombstone(MemoryRecord current, String auditType,
                                      MemoryAudit audit) {
        Objects.requireNonNull(current, "memory record must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE governed_memory_records
                       SET status = 'TOMBSTONE_INDEX_PENDING',
                           index_state = 'DELETE_PENDING'
                     WHERE organization_id = ? AND memory_id = ? AND version = ?
                       AND status IN ('CANDIDATE', 'ACTIVE', 'CONFLICTED')
                    """)) {
                statement.setString(1, current.organizationId().value());
                statement.setString(2, current.memoryId().value());
                statement.setLong(3, current.version());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MEMORY_TOMBSTONE_CONFLICT",
                            "memory is no longer deletable");
                }
            }
            if (audit != null) insertAudit(connection, audit);
            return current.withStatus(MemoryStatus.TOMBSTONE_INDEX_PENDING);
        });
    }

    /** Complete or retain a tombstone after the external index operation. */
    public MemoryRecord finishTombstone(MemoryRecord pending, boolean indexRemoved,
                                        MemoryAudit audit) {
        Objects.requireNonNull(pending, "pending memory record must not be null");
        return SqliteTransaction.execute(database, connection -> {
            MemoryStatus status = indexRemoved
                    ? MemoryStatus.TOMBSTONED : MemoryStatus.TOMBSTONE_INDEX_PENDING;
            String indexState = indexRemoved ? "DELETED" : "FAILED";
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE governed_memory_records
                       SET status = ?, index_state = ?
                     WHERE organization_id = ? AND memory_id = ? AND version = ?
                       AND status = 'TOMBSTONE_INDEX_PENDING'
                    """)) {
                statement.setString(1, status.name());
                statement.setString(2, indexState);
                statement.setString(3, pending.organizationId().value());
                statement.setString(4, pending.memoryId().value());
                statement.setLong(5, pending.version());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MEMORY_TOMBSTONE_STATE_CONFLICT",
                            "memory tombstone state changed");
                }
            }
            if (audit != null) insertAudit(connection, audit);
            return pending.withStatus(status);
        });
    }

    /** Persist the outcome of an injected index upsert without changing metadata status. */
    public void markIndexState(MemoryRecord record, String indexState) {
        Objects.requireNonNull(record, "memory record must not be null");
        Objects.requireNonNull(indexState, "memory index state must not be null");
        if (!List.of("NOT_INDEXED", "INDEXED", "DELETE_PENDING", "DELETED", "FAILED")
                .contains(indexState)) {
            throw new IllegalArgumentException("unknown memory index state");
        }
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE governed_memory_records SET index_state = ?
                     WHERE organization_id = ? AND memory_id = ? AND version = ?
                    """)) {
                statement.setString(1, indexState);
                statement.setString(2, record.organizationId().value());
                statement.setString(3, record.memoryId().value());
                statement.setLong(4, record.version());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MEMORY_INDEX_STATE_NOT_FOUND",
                            "memory index state target is not present");
                }
            }
            return null;
        });
    }

    /** Resolve a conflict by recording an explicit selected source and successor version. */
    public MemoryRecord resolveConflict(MemoryResolutionTask task, MemoryRecord selected,
                                        MemoryRecord resolved, MemoryAudit audit) {
        Objects.requireNonNull(task, "memory resolution task must not be null");
        Objects.requireNonNull(selected, "selected memory source must not be null");
        Objects.requireNonNull(resolved, "resolved memory must not be null");
        return SqliteTransaction.execute(database, connection -> {
            MemoryResolutionTask currentTask = findTask(connection, task.taskId());
            if (currentTask == null || !currentTask.open()) {
                throw new RepositoryException("MEMORY_RESOLUTION_CONFLICT",
                        "memory resolution task is no longer open");
            }
            if (selected.version() != task.leftVersion() && selected.version() != task.rightVersion()) {
                throw new RepositoryException("MEMORY_RESOLUTION_SOURCE_INVALID",
                        "selected memory source is outside the conflict task");
            }
            if (!selected.organizationId().equals(task.organizationId())
                    || !selected.memoryId().equals(task.memoryId())) {
                throw new RepositoryException("MEMORY_CONFLICT_SCOPE_MISMATCH",
                        "selected memory source is outside the conflict scope");
            }
            for (long version : List.of(task.leftVersion(), task.rightVersion())) {
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE governed_memory_records SET status = 'SUPERSEDED'
                         WHERE organization_id = ? AND memory_id = ? AND version = ?
                           AND status = 'CONFLICTED'
                        """)) {
                    statement.setString(1, task.organizationId().value());
                    statement.setString(2, task.memoryId().value());
                    statement.setLong(3, version);
                    statement.executeUpdate();
                }
            }
            insertRecord(connection, resolved);
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE memory_resolution_tasks
                       SET status = 'RESOLVED', resolved_by = ?, selected_version = ?
                     WHERE task_id = ? AND status = 'OPEN'
                    """)) {
                nullable(statement, 1, audit == null ? null : audit.actorId());
                statement.setLong(2, selected.version());
                statement.setString(3, task.taskId().value());
                if (statement.executeUpdate() != 1) {
                    throw new RepositoryException("MEMORY_RESOLUTION_CONFLICT",
                            "memory resolution task changed while resolving");
                }
            }
            if (audit != null) insertAudit(connection, audit);
            return resolved;
        });
    }

    /** Expiration is a durable state transition, not a read-time illusion. */
    public int expireDue(StableId organizationId, Instant now) {
        Objects.requireNonNull(organizationId, "memory organization id must not be null");
        Objects.requireNonNull(now, "memory expiry time must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE governed_memory_records
                       SET status = 'EXPIRED'
                     WHERE organization_id = ? AND expires_at IS NOT NULL AND expires_at <= ?
                       AND status IN ('CANDIDATE', 'ACTIVE', 'CONFLICTED')
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setLong(2, now.toEpochMilli());
                return statement.executeUpdate();
            }
        });
    }

    public List<MemoryAudit> auditTrail(StableId organizationId, StableId memoryId) {
        requireScope(organizationId, memoryId);
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT audit_id, organization_id, memory_id, version, event_type, actor_id,
                           decision_id, detail, created_at
                      FROM memory_governance_audit
                     WHERE organization_id = ? AND memory_id = ?
                     ORDER BY created_at ASC, audit_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, memoryId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    List<MemoryAudit> result = new ArrayList<>();
                    while (rows.next()) {
                        result.add(new MemoryAudit(new StableId(rows.getString("audit_id")),
                                new StableId(rows.getString("organization_id")),
                                new StableId(rows.getString("memory_id")),
                                rows.getLong("version"), rows.getString("event_type"),
                                new StableId(rows.getString("actor_id")),
                                nullableId(rows.getString("decision_id")),
                                rows.getString("detail"),
                                Instant.ofEpochMilli(rows.getLong("created_at"))));
                    }
                    return List.copyOf(result);
                }
            }
        });
    }

    /** Safe diagnostic state for the separated vector/index provider. */
    public String indexState(StableId organizationId, StableId memoryId, long version) {
        requireScope(organizationId, memoryId);
        if (version < 1) throw new IllegalArgumentException("memory version must be positive");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT index_state FROM governed_memory_records
                     WHERE organization_id = ? AND memory_id = ? AND version = ?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, memoryId.value());
                statement.setLong(3, version);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getString(1) : "UNKNOWN";
                }
            }
        });
    }

    private void insertRecord(Connection connection, MemoryRecord record) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO governed_memory_records(
                    memory_id, version, organization_id, scope, owner_id, subject_id,
                    source_refs_json, content_ref, summary, classification,
                    created_by_agent_instance_id, created_at, expires_at, status,
                    supersedes_memory_id, confidence, index_state, content_provider, index_provider)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, record.memoryId().value());
            statement.setLong(2, record.version());
            statement.setString(3, record.organizationId().value());
            statement.setString(4, record.scope().name());
            nullable(statement, 5, record.ownerId());
            nullable(statement, 6, record.subjectId());
            statement.setString(7, refsJson(record.sourceRefs()));
            statement.setString(8, record.contentRef());
            statement.setString(9, record.summary());
            statement.setString(10, record.classification());
            statement.setString(11, record.createdByAgentInstanceId().value());
            statement.setLong(12, record.createdAt().toEpochMilli());
            if (record.expiresAt() == null) statement.setNull(13, Types.BIGINT);
            else statement.setLong(13, record.expiresAt().toEpochMilli());
            statement.setString(14, record.status().name());
            nullable(statement, 15, record.supersedes());
            statement.setDouble(16, record.confidence());
            statement.setString(17, "NOT_INDEXED");
            statement.setString(18, contentProviderName);
            statement.setString(19, indexProviderName);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("MEMORY_RECORD_WRITE_FAILED",
                    "memory metadata write was rejected", failure);
        }
    }

    private static void insertResolutionTask(Connection connection, MemoryResolutionTask task)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO memory_resolution_tasks(
                    task_id, organization_id, memory_id, left_version, right_version,
                    status, created_at, resolved_by, selected_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, task.taskId().value());
            statement.setString(2, task.organizationId().value());
            statement.setString(3, task.memoryId().value());
            statement.setLong(4, task.leftVersion());
            statement.setLong(5, task.rightVersion());
            statement.setString(6, task.status());
            statement.setLong(7, task.createdAt().toEpochMilli());
            nullable(statement, 8, task.resolvedBy());
            if (task.selectedVersion() == null) statement.setNull(9, Types.INTEGER);
            else statement.setLong(9, task.selectedVersion());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("MEMORY_RESOLUTION_WRITE_FAILED",
                    "memory resolution task write was rejected", failure);
        }
    }

    private static void insertAudit(Connection connection, MemoryAudit audit) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO memory_governance_audit(
                    audit_id, organization_id, memory_id, version, event_type,
                    actor_id, decision_id, detail, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, audit.auditId().value());
            statement.setString(2, audit.organizationId().value());
            statement.setString(3, audit.memoryId().value());
            statement.setLong(4, audit.version());
            statement.setString(5, audit.eventType());
            statement.setString(6, audit.actorId().value());
            nullable(statement, 7, audit.decisionId());
            statement.setString(8, audit.detail());
            statement.setLong(9, audit.createdAt().toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new RepositoryException("MEMORY_AUDIT_WRITE_FAILED",
                    "memory governance audit write was rejected", failure);
        }
    }

    private static void updateStatus(Connection connection, MemoryRecord record,
                                     MemoryStatus status) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE governed_memory_records SET status = ?
                 WHERE organization_id = ? AND memory_id = ? AND version = ?
                """)) {
            statement.setString(1, status.name());
            statement.setString(2, record.organizationId().value());
            statement.setString(3, record.memoryId().value());
            statement.setLong(4, record.version());
            if (statement.executeUpdate() != 1) {
                throw new RepositoryException("MEMORY_CONFLICT_SOURCE_MISSING",
                        "memory conflict source is no longer present");
            }
        }
    }

    private static MemoryRecord findCurrent(Connection connection, StableId organizationId,
                                            StableId memoryId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT * FROM governed_memory_records
                 WHERE organization_id = ? AND memory_id = ?
                 ORDER BY version DESC LIMIT 1
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, memoryId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRecord(rows) : null;
            }
        }
    }

    private static MemoryRecord find(Connection connection, StableId organizationId,
                                     StableId memoryId, long version) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM governed_memory_records WHERE organization_id = ?"
                        + " AND memory_id = ? AND version = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, memoryId.value());
            statement.setLong(3, version);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRecord(rows) : null;
            }
        }
    }

    private static MemoryRecord findAny(Connection connection, StableId memoryId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT * FROM governed_memory_records
                 WHERE memory_id = ? ORDER BY version DESC LIMIT 1
                """)) {
            statement.setString(1, memoryId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRecord(rows) : null;
            }
        }
    }

    private static MemoryRecord readRecord(ResultSet rows) throws SQLException {
        Number expires = (Number) rows.getObject("expires_at");
        return new MemoryRecord(
                new StableId(rows.getString("memory_id")), rows.getLong("version"),
                new StableId(rows.getString("organization_id")),
                MemoryScope.valueOf(rows.getString("scope")), nullableId(rows.getString("owner_id")),
                nullableId(rows.getString("subject_id")), parseRefs(rows.getString("source_refs_json")),
                rows.getString("content_ref"), rows.getString("summary"),
                rows.getString("classification"),
                new StableId(rows.getString("created_by_agent_instance_id")),
                Instant.ofEpochMilli(rows.getLong("created_at")),
                expires == null ? null : Instant.ofEpochMilli(expires.longValue()),
                MemoryStatus.valueOf(rows.getString("status")),
                nullableId(rows.getString("supersedes_memory_id")), rows.getDouble("confidence"));
    }

    private static MemoryResolutionTask readTask(ResultSet rows) throws SQLException {
        Number selected = (Number) rows.getObject("selected_version");
        return new MemoryResolutionTask(new StableId(rows.getString("task_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("memory_id")), rows.getLong("left_version"),
                rows.getLong("right_version"), rows.getString("status"),
                Instant.ofEpochMilli(rows.getLong("created_at")),
                nullableId(rows.getString("resolved_by")),
                selected == null ? null : selected.longValue());
    }

    private static MemoryResolutionTask findTask(Connection connection, StableId taskId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT task_id, organization_id, memory_id, left_version, right_version,
                       status, created_at, resolved_by, selected_version
                  FROM memory_resolution_tasks WHERE task_id = ?
                """)) {
            statement.setString(1, taskId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readTask(rows) : null;
            }
        }
    }

    private static List<StableId> parseRefs(String json) {
        if (json == null || json.isBlank()) return List.of();
        List<StableId> result = new ArrayList<>();
        for (var element : JsonParser.parseString(json).getAsJsonArray()) {
            result.add(new StableId(element.getAsString()));
        }
        return List.copyOf(result);
    }

    private static String refsJson(List<StableId> refs) {
        JsonArray array = new JsonArray();
        refs.forEach(ref -> array.add(ref.value()));
        return array.toString();
    }

    private static void requireScope(StableId organizationId, StableId memoryId) {
        Objects.requireNonNull(organizationId, "memory organization id must not be null");
        Objects.requireNonNull(memoryId, "memory id must not be null");
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static String requiredProviderName(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 128) {
            throw new IllegalArgumentException(field + " must be a short non-blank name");
        }
        return result;
    }

    public record MemoryAudit(StableId auditId, StableId organizationId, StableId memoryId,
                              long version, String eventType, StableId actorId,
                              StableId decisionId, String detail, Instant createdAt) {
        public MemoryAudit {
            auditId = Objects.requireNonNull(auditId, "memory audit id must not be null");
            organizationId = Objects.requireNonNull(organizationId,
                    "memory audit organization id must not be null");
            memoryId = Objects.requireNonNull(memoryId, "memory audit memory id must not be null");
            if (version < 1) throw new IllegalArgumentException("memory audit version must be positive");
            eventType = required(eventType, "memory audit event type");
            actorId = Objects.requireNonNull(actorId, "memory audit actor must not be null");
            detail = required(detail, "memory audit detail");
            createdAt = Objects.requireNonNull(createdAt, "memory audit time must not be null");
        }

        private static String required(String value, String name) {
            String result = Objects.requireNonNull(value, name + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(name + " must not be blank or padded");
            }
            if (result.length() > 2_000) throw new IllegalArgumentException(name + " is too long");
            return result;
        }
    }

    public static final class RepositoryException extends IllegalStateException {
        private final String code;

        public RepositoryException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code);
        }

        public RepositoryException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = Objects.requireNonNull(code);
        }

        public String code() {
            return code;
        }
    }
}
