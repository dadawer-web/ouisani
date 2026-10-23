package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Append-only SQLite repository for checksummed canonical Run checkpoints. */
public final class RunCheckpointRepository {

    private static final Gson JSON = new Gson();
    private static final Type NODE_STATES_TYPE = new TypeToken<Map<String, String>>() { }.getType();
    private final SqliteConnectionFactory database;

    public RunCheckpointRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /** Appends one checkpoint for one already committed-or-to-be-committed control event. */
    public AppendResult append(RunCheckpoint checkpoint, long eventSequence) {
        Objects.requireNonNull(checkpoint, "checkpoint must not be null");
        if (eventSequence <= 0) return AppendResult.rejected("CHECKPOINT_SEQUENCE_INVALID");
        if (!checkpoint.checksumMatches()) return AppendResult.rejected("CHECKPOINT_CHECKSUM_MISMATCH");
        try {
            RunControlJournal.AppendResult result = SqliteTransaction.execute(database,
                    connection -> insertOnConnection(connection, checkpoint, eventSequence));
            return result.accepted() ? AppendResult.acceptedResult()
                    : AppendResult.rejected(result.reasonCode());
        } catch (RepositoryException failure) {
            return AppendResult.rejected(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejected("CHECKPOINT_WRITE_REJECTED");
        }
    }

    public Optional<RunCheckpoint> findLatest(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "checkpoint organization id must not be null");
        Objects.requireNonNull(runId, "checkpoint run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT checkpoint_id, organization_id, run_id, node_id, event_sequence,
                           action_id, action_digest, resource_operation, node_state,
                           replayability, summary, created_at, checksum, schema_version,
                           plan_version_id, organization_version_id, node_states_json,
                           artifact_refs_json, memory_refs_json, last_event_sequence,
                           pending_action_refs_json
                      FROM run_checkpoints
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY event_sequence DESC, checkpoint_id DESC
                     LIMIT 1
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Reads one checkpoint only when both Organization and Run scope match. */
    public Optional<RunCheckpoint> find(StableId organizationId, StableId runId,
                                        StableId checkpointId) {
        Objects.requireNonNull(organizationId, "checkpoint organization id must not be null");
        Objects.requireNonNull(runId, "checkpoint run id must not be null");
        Objects.requireNonNull(checkpointId, "checkpoint id must not be null");
        return SqliteTransaction.execute(database, connection -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT checkpoint_id, organization_id, run_id, node_id, event_sequence,
                           action_id, action_digest, resource_operation, node_state,
                           replayability, summary, created_at, checksum, schema_version,
                           plan_version_id, organization_version_id, node_states_json,
                           artifact_refs_json, memory_refs_json, last_event_sequence,
                           pending_action_refs_json
                      FROM run_checkpoints
                     WHERE organization_id = ? AND run_id = ? AND checkpoint_id = ?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, checkpointId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    public List<RunCheckpoint> findAll(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "checkpoint organization id must not be null");
        Objects.requireNonNull(runId, "checkpoint run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunCheckpoint> result = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT checkpoint_id, organization_id, run_id, node_id, event_sequence,
                           action_id, action_digest, resource_operation, node_state,
                           replayability, summary, created_at, checksum, schema_version,
                           plan_version_id, organization_version_id, node_states_json,
                           artifact_refs_json, memory_refs_json, last_event_sequence,
                           pending_action_refs_json
                      FROM run_checkpoints
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY event_sequence ASC, checkpoint_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readVerified(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Only clean, allow-listed read checkpoints may feed a future continuation planner. */
    public List<RunCheckpoint> reusableReadOnly(StableId organizationId, StableId runId) {
        return findAll(organizationId, runId).stream()
                .filter(RunCheckpoint::mayReuseReadOnlyResult)
                .toList();
    }

    static RunControlJournal.AppendResult insertOnConnection(Connection connection,
                                                              RunCheckpoint checkpoint,
                                                              long eventSequence)
            throws SQLException {
        RunCheckpoint persisted = checkpoint.lastEventSequence() == 0
                ? checkpoint.withLastEventSequence(eventSequence) : checkpoint;
        if (persisted.lastEventSequence() != eventSequence) {
            return RunControlJournal.AppendResult.rejectedResult("CHECKPOINT_SEQUENCE_CONFLICT");
        }
        if (!persisted.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult("CHECKPOINT_CHECKSUM_MISMATCH");
        }
        RunCheckpoint existing = findById(connection, persisted.checkpointId());
        if (existing != null) {
            if (same(existing, persisted, eventSequence, connection)) {
                return RunControlJournal.AppendResult.acceptedResult();
            }
            return RunControlJournal.AppendResult.rejectedResult("CHECKPOINT_ID_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_checkpoints(
                    checkpoint_id, organization_id, run_id, node_id, event_sequence,
                    action_id, action_digest, resource_operation, node_state,
                    replayability, summary, created_at, checksum, schema_version,
                    plan_version_id, organization_version_id, node_states_json,
                    artifact_refs_json, memory_refs_json, last_event_sequence,
                    pending_action_refs_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, persisted.checkpointId().value());
            statement.setString(2, persisted.organizationId().value());
            statement.setString(3, persisted.runId().value());
            statement.setString(4, persisted.nodeId().value());
            statement.setLong(5, eventSequence);
            nullable(statement, 6, persisted.actionId());
            nullableText(statement, 7, persisted.actionDigest());
            statement.setString(8, persisted.resourceOperation());
            statement.setString(9, persisted.nodeState());
            statement.setString(10, persisted.replayability().name());
            statement.setString(11, persisted.summary());
            statement.setLong(12, persisted.createdAt().toEpochMilli());
            statement.setString(13, persisted.checksum());
            statement.setString(14, persisted.schemaVersion().toString());
            nullable(statement, 15, persisted.planVersionId());
            nullable(statement, 16, persisted.organizationVersionId());
            statement.setString(17, JSON.toJson(persisted.nodeStates()));
            statement.setString(18, refsJson(persisted.artifactRefs()));
            statement.setString(19, refsJson(persisted.memoryRefs()));
            statement.setLong(20, persisted.lastEventSequence());
            statement.setString(21, refsJson(persisted.pendingActionRefs()));
            try {
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("CHECKPOINT_WRITE_REJECTED", failure);
            }
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    private static boolean same(RunCheckpoint existing, RunCheckpoint requested,
                                long eventSequence, Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT event_sequence FROM run_checkpoints WHERE checkpoint_id = ?")) {
            statement.setString(1, existing.checkpointId().value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getLong(1) == eventSequence
                        && existing.equals(requested);
            }
        }
    }

    private static RunCheckpoint findById(Connection connection, StableId checkpointId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT checkpoint_id, organization_id, run_id, node_id, event_sequence,
                       action_id, action_digest, resource_operation, node_state,
                       replayability, summary, created_at, checksum, schema_version,
                       plan_version_id, organization_version_id, node_states_json,
                       artifact_refs_json, memory_refs_json, last_event_sequence,
                       pending_action_refs_json
                  FROM run_checkpoints WHERE checkpoint_id = ?
                """)) {
            statement.setString(1, checkpointId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunCheckpoint readVerified(ResultSet rows) throws SQLException {
        String schema = rows.getString("schema_version");
        SchemaVersion schemaVersion = SchemaVersion.parse(schema == null ? "1.0" : schema);
        long lastEventSequence = rows.getLong("last_event_sequence");
        RunCheckpoint checkpoint = new RunCheckpoint(
                new StableId(rows.getString("checkpoint_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                nullableId(rows.getString("action_id")),
                rows.getString("action_digest"),
                rows.getString("resource_operation"),
                rows.getString("node_state"),
                RunCheckpoint.Replayability.valueOf(rows.getString("replayability")),
                rows.getString("summary"),
                java.time.Instant.ofEpochMilli(rows.getLong("created_at")),
                rows.getString("checksum"), schemaVersion,
                nullableId(rows.getString("plan_version_id")),
                nullableId(rows.getString("organization_version_id")),
                parseNodeStates(rows.getString("node_states_json")),
                parseRefs(rows.getString("artifact_refs_json")),
                parseRefs(rows.getString("memory_refs_json")), lastEventSequence,
                parseRefs(rows.getString("pending_action_refs_json")));
        if (!checkpoint.checksumMatches()) {
            throw new RepositoryException("CHECKPOINT_CHECKSUM_MISMATCH", null);
        }
        return checkpoint;
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static Map<String, String> parseNodeStates(String json) {
        if (json == null || json.isBlank()) return Map.of();
        Map<String, String> result = JSON.fromJson(json, NODE_STATES_TYPE);
        return result == null ? Map.of() : Map.copyOf(result);
    }

    private static List<StableId> parseRefs(String json) {
        if (json == null || json.isBlank()) return List.of();
        JsonArray values = JsonParser.parseString(json).getAsJsonArray();
        List<StableId> result = new ArrayList<>();
        values.forEach(value -> result.add(new StableId(value.getAsString())));
        return List.copyOf(result);
    }

    private static String refsJson(List<StableId> refs) {
        JsonArray values = new JsonArray();
        refs.forEach(ref -> values.add(ref.value()));
        return values.toString();
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void nullableText(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static final class RepositoryException extends IllegalStateException {
        private final String code;

        private RepositoryException(String code, Throwable cause) {
            super(cause);
            this.code = Objects.requireNonNull(code);
        }
    }

    public record AppendResult(boolean accepted, String reasonCode) {
        public static AppendResult acceptedResult() {
            return new AppendResult(true, "");
        }

        public static AppendResult rejected(String code) {
            return new AppendResult(false, Objects.requireNonNull(code));
        }
    }
}
