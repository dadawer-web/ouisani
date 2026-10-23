package com.ouisani.aios.core.controlplane.application;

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
import java.time.Instant;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** SQLite source of truth for admitted read-only Resume result facts. */
public final class RunResumeResultRepository {

    private static final Type NODE_STATES_TYPE = new TypeToken<Map<String, String>>() { }.getType();
    private final SqliteConnectionFactory database;

    public RunResumeResultRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunResumeResultFact> find(StableId organizationId, StableId runId,
                                               StableId resultId) {
        Objects.requireNonNull(organizationId, "resume result organization id must not be null");
        Objects.requireNonNull(runId, "resume result run id must not be null");
        Objects.requireNonNull(resultId, "resume result id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND result_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, resultId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    public Optional<RunResumeResultFact> findByLease(StableId organizationId, StableId runId,
                                                      StableId resumeLeaseId) {
        Objects.requireNonNull(organizationId, "resume result organization id must not be null");
        Objects.requireNonNull(runId, "resume result run id must not be null");
        Objects.requireNonNull(resumeLeaseId, "resume result lease id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND resume_lease_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, resumeLeaseId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Inserts a result only after the consumed Resume Lease admission is proven on this connection. */
    static RunControlJournal.AppendResult insertOnConnection(Connection connection,
                                                               RunResumeResultFact result,
                                                               long eventSequence)
            throws SQLException {
        if (eventSequence <= 0) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_RESULT_EVENT_SEQUENCE_INVALID");
        }
        if (!result.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_RESULT_CHECKSUM_MISMATCH");
        }
        RunResumeResultFact existing = findByIdOnConnection(connection, result.resultId());
        if (existing != null) {
            return existing.equals(result)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult("RESUME_RESULT_ID_CONFLICT");
        }
        RunResumeResultFact leaseResult = findByLeaseOnConnection(connection,
                result.organizationId(), result.runId(), result.resumeLeaseId());
        if (leaseResult != null) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_RESULT_LEASE_CONFLICT");
        }
        String admissionError = validateConsumedAdmission(connection, result);
        if (admissionError != null) {
            return RunControlJournal.AppendResult.rejectedResult(admissionError);
        }
        String checkpointError = validateCheckpoint(connection, result);
        if (checkpointError != null) {
            return RunControlJournal.AppendResult.rejectedResult(checkpointError);
        }
        for (StableId artifact : result.artifactRefs()) {
            if (!artifactExists(connection, result.organizationId(), result.runId(), artifact)) {
                return RunControlJournal.AppendResult.rejectedResult(
                        "RESUME_RESULT_ARTIFACT_NOT_FOUND");
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_result_facts(
                    result_id, resume_lease_id, authorization_id, checkpoint_id,
                    organization_id, run_id, node_id, action_id, agent_instance_id,
                    assignment_lease_id, action_digest, result_status, summary,
                    artifact_refs_json, observed_at, recorded_by, event_sequence, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, result.resultId().value());
            statement.setString(2, result.resumeLeaseId().value());
            statement.setString(3, result.authorizationId().value());
            statement.setString(4, result.checkpointId().value());
            statement.setString(5, result.organizationId().value());
            statement.setString(6, result.runId().value());
            statement.setString(7, result.nodeId().value());
            nullable(statement, 8, result.actionId());
            statement.setString(9, result.agentInstanceId().value());
            statement.setString(10, result.assignmentLeaseId().value());
            statement.setString(11, result.actionDigest());
            statement.setString(12, result.resultStatus().name());
            statement.setString(13, result.summary());
            statement.setString(14, refsJson(result.artifactRefs()));
            statement.setLong(15, result.observedAt().toEpochMilli());
            statement.setString(16, result.recordedBy());
            statement.setLong(17, eventSequence);
            statement.setString(18, result.checksum());
            statement.executeUpdate();
            return RunControlJournal.AppendResult.acceptedResult();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult("RESUME_RESULT_WRITE_REJECTED");
        }
    }

    private static String validateConsumedAdmission(Connection connection,
                                                    RunResumeResultFact result)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT c.authorization_id, c.agent_instance_id, c.assignment_lease_id,
                       c.action_digest, c.consumption_id, c.idempotency_key,
                       c.consumed_by, c.consumed_at, c.checksum, l.status
                  FROM run_resume_lease_consumptions c
                  JOIN run_resume_leases l ON l.resume_lease_id = c.resume_lease_id
                 WHERE c.resume_lease_id = ? AND c.organization_id = ? AND c.run_id = ?
                """)) {
            statement.setString(1, result.resumeLeaseId().value());
            statement.setString(2, result.organizationId().value());
            statement.setString(3, result.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return "RESUME_RESULT_ADMISSION_REQUIRED";
                if (!"CONSUMED".equals(rows.getString("status"))) {
                    return "RESUME_RESULT_LEASE_NOT_CONSUMED";
                }
                if (!result.authorizationId().value().equals(rows.getString("authorization_id"))
                        || !result.agentInstanceId().value()
                        .equals(rows.getString("agent_instance_id"))
                        || !result.assignmentLeaseId().value()
                        .equals(rows.getString("assignment_lease_id"))
                        || !result.actionDigest().equals(rows.getString("action_digest"))) {
                    return "RESUME_RESULT_ADMISSION_BINDING_MISMATCH";
                }
                try {
                    RunResumeLeaseConsumption consumption = new RunResumeLeaseConsumption(
                            new StableId(rows.getString("consumption_id")),
                            result.resumeLeaseId(),
                            new StableId(rows.getString("authorization_id")),
                            result.organizationId(), result.runId(),
                            new StableId(rows.getString("agent_instance_id")),
                            new StableId(rows.getString("assignment_lease_id")),
                            rows.getString("action_digest"),
                            rows.getString("idempotency_key"), rows.getString("consumed_by"),
                            Instant.ofEpochMilli(rows.getLong("consumed_at")),
                            rows.getString("checksum"));
                    if (!consumption.checksumMatches()) {
                        return "RESUME_RESULT_ADMISSION_CHECKSUM_MISMATCH";
                    }
                } catch (RuntimeException invalidFact) {
                    return "RESUME_RESULT_ADMISSION_CHECKSUM_MISMATCH";
                }
                return null;
            }
        }
    }

    private static String validateCheckpoint(Connection connection, RunResumeResultFact result)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, node_id, action_id, action_digest,
                       resource_operation, node_state, replayability, summary, created_at, checksum,
                       schema_version, plan_version_id, organization_version_id,
                       node_states_json, artifact_refs_json, memory_refs_json,
                       last_event_sequence, pending_action_refs_json
                  FROM run_checkpoints
                 WHERE checkpoint_id = ? AND organization_id = ? AND run_id = ?
                """)) {
            statement.setString(1, result.checkpointId().value());
            statement.setString(2, result.organizationId().value());
            statement.setString(3, result.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return "RESUME_RESULT_CHECKPOINT_NOT_FOUND";
                if (!"READ_ONLY_REUSABLE".equals(rows.getString("replayability"))) {
                    return "RESUME_RESULT_CHECKPOINT_NOT_REUSABLE";
                }
                try {
                    RunCheckpoint checkpoint = new RunCheckpoint(
                            result.checkpointId(), new StableId(rows.getString("organization_id")),
                            new StableId(rows.getString("run_id")),
                            new StableId(rows.getString("node_id")),
                            nullableId(rows.getString("action_id")),
                            rows.getString("action_digest"), rows.getString("resource_operation"),
                            rows.getString("node_state"),
                            RunCheckpoint.Replayability.valueOf(rows.getString("replayability")),
                            rows.getString("summary"),
                            Instant.ofEpochMilli(rows.getLong("created_at")),
                            rows.getString("checksum"),
                            SchemaVersion.parse(rows.getString("schema_version")),
                            nullableId(rows.getString("plan_version_id")),
                            nullableId(rows.getString("organization_version_id")),
                            parseNodeStates(rows.getString("node_states_json")),
                            parseRefs(rows.getString("artifact_refs_json")),
                            parseRefs(rows.getString("memory_refs_json")),
                            rows.getLong("last_event_sequence"),
                            parseRefs(rows.getString("pending_action_refs_json")));
                    if (!checkpoint.checksumMatches()) {
                        return "RESUME_RESULT_CHECKPOINT_CHECKSUM_MISMATCH";
                    }
                } catch (RuntimeException invalidFact) {
                    return "RESUME_RESULT_CHECKPOINT_CHECKSUM_MISMATCH";
                }
                if (!result.nodeId().value().equals(rows.getString("node_id"))
                        || !result.actionDigest().equals(rows.getString("action_digest"))) {
                    return "RESUME_RESULT_CHECKPOINT_BINDING_MISMATCH";
                }
                String actionId = rows.getString("action_id");
                if (!Objects.equals(result.actionId() == null ? null : result.actionId().value(),
                        actionId)) {
                    return "RESUME_RESULT_CHECKPOINT_BINDING_MISMATCH";
                }
                return null;
            }
        }
    }

    private static boolean artifactExists(Connection connection, StableId organizationId,
                                          StableId runId, StableId artifactId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM artifact_metadata
                 WHERE artifact_id = ? AND organization_id = ? AND run_id = ?
                """)) {
            statement.setString(1, artifactId.value());
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static RunResumeResultFact findByIdOnConnection(Connection connection,
                                                             StableId resultId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE result_id = ?")) {
            statement.setString(1, resultId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunResumeResultFact findByLeaseOnConnection(Connection connection,
                                                                StableId organizationId,
                                                                StableId runId,
                                                                StableId resumeLeaseId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE organization_id = ? AND run_id = ? AND resume_lease_id = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, resumeLeaseId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT result_id, resume_lease_id, authorization_id, checkpoint_id,
                       organization_id, run_id, node_id, action_id, agent_instance_id,
                       assignment_lease_id, action_digest, result_status, summary,
                       artifact_refs_json, observed_at, recorded_by, event_sequence, checksum
                  FROM run_resume_result_facts
                """;
    }

    private static RunResumeResultFact readVerified(ResultSet rows) throws SQLException {
        RunResumeResultFact result = new RunResumeResultFact(
                new StableId(rows.getString("result_id")),
                new StableId(rows.getString("resume_lease_id")),
                new StableId(rows.getString("authorization_id")),
                new StableId(rows.getString("checkpoint_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                nullableId(rows.getString("action_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("assignment_lease_id")),
                rows.getString("action_digest"),
                RunResumeResultFact.ResultStatus.valueOf(rows.getString("result_status")),
                rows.getString("summary"), parseRefs(rows.getString("artifact_refs_json")),
                Instant.ofEpochMilli(rows.getLong("observed_at")), rows.getString("recorded_by"),
                rows.getString("checksum"));
        if (!result.checksumMatches()) {
            throw new RepositoryException("RESUME_RESULT_CHECKSUM_MISMATCH");
        }
        return result;
    }

    private static List<StableId> parseRefs(String json) {
        JsonArray values = JsonParser.parseString(json).getAsJsonArray();
        List<StableId> result = new ArrayList<>();
        values.forEach(value -> result.add(new StableId(value.getAsString())));
        return List.copyOf(result);
    }

    private static Map<String, String> parseNodeStates(String json) {
        if (json == null || json.isBlank()) return Map.of();
        Map<String, String> result = new com.google.gson.Gson().fromJson(json, NODE_STATES_TYPE);
        return result == null ? Map.of() : Map.copyOf(result);
    }

    private static String refsJson(List<StableId> refs) {
        JsonArray values = new JsonArray();
        refs.forEach(ref -> values.add(ref.value()));
        return values.toString();
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static final class RepositoryException extends IllegalStateException {
        private RepositoryException(String code) {
            super(code);
        }
    }
}
