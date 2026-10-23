package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite repository for structured evidence references and summaries only. */
public final class EvidenceRepository {

    private final SqliteConnectionFactory database;

    public EvidenceRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public EvidenceRecord insert(EvidenceRecord value) {
        Objects.requireNonNull(value, "evidence record must not be null");
        return SqliteTransaction.execute(database, connection -> {
            validateRunScope(connection, value.organizationId(), value.runId());
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO evidence_records(
                        evidence_id, organization_id, run_id, artifact_id,
                        route_decision_id, delegation_id, policy_decision_id, approval_id,
                        action_id, agent_message_id, memory_ref_id, kind, summary,
                        created_at, status, gap_code, result_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.evidenceId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.runId().value());
                nullable(statement, 4, value.artifactId());
                nullable(statement, 5, value.routeDecisionId());
                nullable(statement, 6, value.delegationId());
                nullable(statement, 7, value.policyDecisionId());
                nullable(statement, 8, value.approvalId());
                nullable(statement, 9, value.actionId());
                nullable(statement, 10, value.agentMessageId());
                nullable(statement, 11, value.memoryRefId());
                statement.setString(12, value.kind());
                statement.setString(13, value.summary());
                statement.setLong(14, value.createdAt().toEpochMilli());
                statement.setString(15, value.status().name());
                if (value.gapCode() == null) statement.setNull(16, Types.VARCHAR);
                else statement.setString(16, value.gapCode());
                nullable(statement, 17, value.resultId());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("EVIDENCE_CONFLICT",
                        "evidence record write was rejected");
            }
            return value;
        });
    }

    public Optional<EvidenceRecord> find(StableId organizationId, StableId evidenceId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(evidenceId, "evidence id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(find(connection, organizationId, evidenceId)));
    }

    public Optional<EvidenceRecord> findAny(StableId evidenceId) {
        Objects.requireNonNull(evidenceId, "evidence id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findAny(connection, evidenceId)));
    }

    public List<EvidenceRecord> findByArtifact(StableId organizationId, StableId artifactId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(artifactId, "artifact id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<EvidenceRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT evidence_id, organization_id, run_id, artifact_id,
                           route_decision_id, delegation_id, policy_decision_id, approval_id,
                           action_id, agent_message_id, memory_ref_id, kind, summary,
                           created_at, status, gap_code, result_id
                      FROM evidence_records
                     WHERE organization_id = ? AND artifact_id = ?
                     ORDER BY created_at, evidence_id
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, artifactId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(record(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Returns only metadata references belonging to the requested run scope. */
    public List<EvidenceRecord> findByRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<EvidenceRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ?"
                    + " ORDER BY created_at, evidence_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(record(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /**
     * Reverse lookup for canonical memory provenance.  Both organization and
     * Run are predicates so a memory reference cannot be used to cross a
     * tenant or Run boundary.
     */
    public List<EvidenceRecord> findByMemoryRef(StableId organizationId, StableId runId,
                                                StableId memoryId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Objects.requireNonNull(memoryId, "memory id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<EvidenceRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND memory_ref_id = ?"
                    + " ORDER BY created_at, evidence_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, memoryId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(record(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Reverse lookup for an Action Ledger fact in the same Run scope. */
    public List<EvidenceRecord> findByAction(StableId organizationId, StableId runId,
                                             StableId actionId) {
        return findByReference(organizationId, runId, "action_id", actionId);
    }

    /** Reverse lookup for a DelegationLease fact in the same Run scope. */
    public List<EvidenceRecord> findByDelegation(StableId organizationId, StableId runId,
                                                 StableId delegationId) {
        return findByReference(organizationId, runId, "delegation_id", delegationId);
    }

    /** Reverse lookup for a PolicyDecision fact in the same Run scope. */
    public List<EvidenceRecord> findByPolicyDecision(StableId organizationId, StableId runId,
                                                     StableId policyDecisionId) {
        return findByReference(organizationId, runId, "policy_decision_id", policyDecisionId);
    }

    /** Reverse lookup for an Approval fact in the same Run scope. */
    public List<EvidenceRecord> findByApproval(StableId organizationId, StableId runId,
                                               StableId approvalId) {
        return findByReference(organizationId, runId, "approval_id", approvalId);
    }

    /** Reverse lookup for a route decision, without exposing unscoped rows. */
    public List<EvidenceRecord> findByRouteDecision(StableId organizationId, StableId runId,
                                                    StableId routeDecisionId) {
        return findByReference(organizationId, runId, "route_decision_id", routeDecisionId);
    }

    /** Reverse lookup for a structured AgentMessage reference. */
    public List<EvidenceRecord> findByAgentMessage(StableId organizationId, StableId runId,
                                                   StableId messageId) {
        return findByReference(organizationId, runId, "agent_message_id", messageId);
    }

    /** Reverse lookup for a result/artifact produced by an operation. */
    public List<EvidenceRecord> findByResult(StableId organizationId, StableId runId,
                                             StableId resultId) {
        return findByReference(organizationId, runId, "result_id", resultId);
    }

    private List<EvidenceRecord> findByReference(StableId organizationId, StableId runId,
                                                 String column, StableId referenceId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Objects.requireNonNull(referenceId, "reference id must not be null");
        if (!List.of("action_id", "delegation_id", "policy_decision_id", "approval_id",
                "route_decision_id", "agent_message_id", "result_id").contains(column)) {
            throw new IllegalArgumentException("unsupported evidence reference");
        }
        return SqliteTransaction.execute(database, connection -> {
            List<EvidenceRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND " + column + " = ?"
                    + " ORDER BY created_at, evidence_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, referenceId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(record(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** True only when the durable Run belongs to the requested organization. */
    public boolean runExistsInScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM control_plane_runs WHERE run_id = ? AND organization_id = ?")) {
                statement.setString(1, runId.value());
                statement.setString(2, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    public boolean policyDecisionExists(Connection connection, StableId organizationId,
                                        StableId runId, StableId decisionId) throws SQLException {
        return existsInScope(connection, "policy_decisions", "decision_id",
                organizationId, runId, decisionId);
    }

    public boolean policyDecisionExists(StableId organizationId, StableId runId,
                                        StableId decisionId) {
        return SqliteTransaction.execute(database, connection ->
                policyDecisionExists(connection, organizationId, runId, decisionId));
    }

    public boolean approvalExists(Connection connection, StableId organizationId,
                                  StableId runId, StableId decisionId) throws SQLException {
        return existsInScope(connection, "approval_requests", "decision_id",
                organizationId, runId, decisionId);
    }

    public boolean approvalExists(StableId organizationId, StableId runId,
                                  StableId decisionId) {
        return SqliteTransaction.execute(database, connection ->
                approvalExists(connection, organizationId, runId, decisionId));
    }

    /** Verifies an AgentMessage reference in the same organization/run scope. */
    public boolean agentMessageExists(Connection connection, StableId organizationId,
                                      StableId runId, StableId messageId) throws SQLException {
        return existsInScope(connection, "agent_messages", "message_id",
                organizationId, runId, messageId);
    }

    public boolean agentMessageExists(StableId organizationId, StableId runId,
                                      StableId messageId) {
        return SqliteTransaction.execute(database, connection ->
                agentMessageExists(connection, organizationId, runId, messageId));
    }

    /** Distinguishes a missing message from a cross-organization reference. */
    public boolean agentMessageExistsAny(StableId messageId) {
        Objects.requireNonNull(messageId, "agent message id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM agent_messages WHERE message_id = ?")) {
                statement.setString(1, messageId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    private static EvidenceRecord find(Connection connection, StableId organizationId,
                                       StableId evidenceId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE evidence_id = ? AND organization_id = ?")) {
            statement.setString(1, evidenceId.value());
            statement.setString(2, organizationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? record(rows) : null;
            }
        }
    }

    private static EvidenceRecord findAny(Connection connection, StableId evidenceId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE evidence_id = ?")) {
            statement.setString(1, evidenceId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? record(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT evidence_id, organization_id, run_id, artifact_id,
                       route_decision_id, delegation_id, policy_decision_id, approval_id,
                       action_id, agent_message_id, memory_ref_id, kind, summary,
                       created_at, status, gap_code, result_id
                  FROM evidence_records
                """;
    }

    private static EvidenceRecord record(ResultSet rows) throws SQLException {
        return new EvidenceRecord(
                new StableId(rows.getString("evidence_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                nullableId(rows.getString("artifact_id")),
                nullableId(rows.getString("route_decision_id")),
                nullableId(rows.getString("delegation_id")),
                nullableId(rows.getString("policy_decision_id")),
                nullableId(rows.getString("approval_id")),
                nullableId(rows.getString("action_id")),
                nullableId(rows.getString("agent_message_id")),
                nullableId(rows.getString("memory_ref_id")),
                rows.getString("kind"), rows.getString("summary"),
                java.time.Instant.ofEpochMilli(rows.getLong("created_at")),
                com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus
                        .valueOf(rows.getString("status")), rows.getString("gap_code"),
                nullableId(rows.getString("result_id")));
    }

    private static boolean existsInScope(Connection connection, String table, String idColumn,
                                         StableId organizationId, StableId runId, StableId id)
            throws SQLException {
        String sql = "SELECT 1 FROM " + table + " WHERE " + idColumn
                + " = ? AND organization_id = ? AND run_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id.value());
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void validateRunScope(Connection connection, StableId organizationId,
                                         StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT organization_id FROM control_plane_runs WHERE run_id = ?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new RepositoryException("RUN_NOT_FOUND",
                        "run is not found");
                if (!organizationId.value().equals(rows.getString(1))) {
                    throw new RepositoryException("ORGANIZATION_SCOPE_DENIED",
                            "organization and run scope do not match");
                }
            }
        }
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    public static final class RepositoryException extends IllegalStateException {
        private final String code;

        public RepositoryException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code);
        }

        public String code() {
            return code;
        }
    }
}
