package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable owner and invalidation boundary for explicit Run continuation.
 *
 * <p>A continuation request is claimed in the Organization/Run/idempotency
 * scope before any invalidation or runtime rebuild is attempted.  Stale
 * execution, delegation, policy and approval facts are invalidated on one
 * SQLite connection and the boundary event/evidence are committed in that
 * same transaction.  This repository never starts a thread, calls an
 * adapter, or stores a provider object.</p>
 */
public final class RunContinuationRepository {

    private final SqliteConnectionFactory database;

    public RunContinuationRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /** Atomically claims one explicit continuation operation. */
    public ClaimResult claim(ClaimCommand command) {
        Objects.requireNonNull(command, "continuation claim must not be null");
        return SqliteTransaction.execute(database, connection -> {
            int inserted;
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT OR IGNORE INTO run_continuation_operations(
                        operation_id, organization_id, run_id, checkpoint_id,
                        idempotency_key, request_fingerprint, owner_token, status,
                        result_json, reason_code, created_at, updated_at, version)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'CLAIMED', NULL, NULL, ?, ?, 0)
                    """)) {
                statement.setString(1, command.operationId().value());
                statement.setString(2, command.organizationId().value());
                statement.setString(3, command.runId().value());
                statement.setString(4, command.checkpointId().value());
                statement.setString(5, command.idempotencyKey());
                statement.setString(6, command.requestFingerprint());
                statement.setString(7, command.ownerToken());
                statement.setLong(8, command.requestedAt().toEpochMilli());
                statement.setLong(9, command.requestedAt().toEpochMilli());
                inserted = statement.executeUpdate();
            }

            Operation operation = findByScopeKeyOnConnection(connection,
                    command.organizationId(), command.runId(), command.idempotencyKey());
            if (inserted == 1 && operation != null) {
                return ClaimResult.claimed(operation);
            }
            if (operation == null) {
                Operation byId = findOnConnection(connection, command.operationId());
                if (byId != null) return ClaimResult.conflict("CONTINUATION_OPERATION_ID_CONFLICT");
                throw new RepositoryException("CONTINUATION_CLAIM_NOT_VISIBLE",
                        "SQLite accepted no continuation claim and no scoped row is visible");
            }
            if (!operation.checkpointId().equals(command.checkpointId())
                    || !operation.requestFingerprint().equals(command.requestFingerprint())) {
                return ClaimResult.conflict("CONTINUATION_REQUEST_CONFLICT");
            }
            if (operation.status() == OperationStatus.CLAIMED
                    && !operation.ownerToken().equals(command.ownerToken())) {
                return ClaimResult.inProgress(operation);
            }
            if (operation.status() == OperationStatus.CLAIMED) {
                // A prior owner may have crashed after the runtime boundary
                // issued a new lease but before completion was committed.
                // Never call that boundary a second time: an unresolved
                // claim is observable IN_PROGRESS and must be reconciled
                // explicitly.
                return ClaimResult.inProgress(operation);
            }
            return ClaimResult.idempotent(operation);
        });
    }

    /** Returns one operation only inside the requested Organization/Run scope. */
    public Optional<Operation> find(StableId organizationId, StableId runId,
                                    String idempotencyKey) {
        requireScope(organizationId, runId);
        requireText(idempotencyKey, "idempotencyKey");
        return SqliteTransaction.execute(database, connection -> Optional.ofNullable(
                findByScopeKeyOnConnection(connection, organizationId, runId, idempotencyKey)));
    }

    public Optional<Operation> findByOperationId(StableId organizationId, StableId runId,
                                                 StableId operationId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(operationId, "continuation operation id must not be null");
        return SqliteTransaction.execute(database, connection -> Optional.ofNullable(
                findOnConnection(connection, operationId, organizationId, runId)));
    }

    /**
     * Invalidates all stale facts and records one durable boundary event.  The
     * operation must already be claimed by the same owner.  Updates are
     * scoped by both Organization and Run, so a valid identifier from another
     * Run cannot be invalidated accidentally.
     */
    public InvalidationResult invalidateForResume(InvalidationCommand command) {
        Objects.requireNonNull(command, "continuation invalidation must not be null");
        return SqliteTransaction.execute(database, connection -> {
            Operation operation = findOnConnection(connection, command.operationId(),
                    command.organizationId(), command.runId());
            if (operation == null) return InvalidationResult.rejected("CONTINUATION_OPERATION_NOT_FOUND");
            if (operation.status() != OperationStatus.CLAIMED
                    || !operation.ownerToken().equals(command.ownerToken())) {
                return InvalidationResult.rejected("CONTINUATION_OWNER_NOT_ACTIVE");
            }
            Scope scope = findScopeOnConnection(connection, command.organizationId(),
                    command.runId());
            if (scope == null) return InvalidationResult.rejected("CONTINUATION_RUN_SCOPE_NOT_FOUND");

            StableId eventId = new StableId("resume-boundary-" + command.operationId().value());
            // A process may have been terminated after the invalidation
            // transaction committed but before the owner recorded completion.
            // Re-entering with the same owner is therefore idempotent and
            // must not attempt to insert the same boundary event twice.
            if (SqliteRunControlJournal.findEventOnConnection(connection, eventId).isPresent()) {
                return new InvalidationResult(true, "CONTINUATION_FACTS_ALREADY_INVALIDATED",
                        eventId, 0, 0, 0, 0, 0);
            }

            long sequence = SqliteRunControlJournal.nextSequenceOnConnection(connection,
                    command.organizationId(), command.runId());
            int delegationCount = updateDelegations(connection, command);
            int approvalCount = invalidateApprovals(connection, command);
            int policyLeaseCount = invalidatePolicyLeases(connection, command);
            int executionLeaseCount = invalidateExecutionLeases(connection, command, sequence);
            int agentCount = interruptAgents(connection, command, sequence);

            EventEnvelope event = new EventEnvelope(
                    SchemaVersion.V1_0, eventId, ControlPlaneEvent.Type.RUN_PROGRESS, sequence,
                    command.observedAt(), "resume:" + command.operationId().value(),
                    new EventPayload.Data("run.resume.reauthorization.boundary", Map.of(
                            "operationId", command.operationId().value(),
                            "checkpointId", operation.checkpointId().value(),
                            "executionLeasesInvalidated", Integer.toString(executionLeaseCount),
                            "delegationsInvalidated", Integer.toString(delegationCount),
                            "approvalsInvalidated", Integer.toString(approvalCount),
                            "policyLeasesInvalidated", Integer.toString(policyLeaseCount),
                            "agentInstancesInterrupted", Integer.toString(agentCount))),
                    command.organizationId(), null, null, null, scope.resourceSpaceId(),
                    scope.missionId(), command.runId(), null, scope.policySetId());
            SqliteRunControlJournal.insertTimeline(connection, event);
            SqliteRunControlJournal.insertOutbox(connection, event);
            SqliteRunControlJournal.insertEvidence(connection, new EvidenceRecord(
                    new StableId("resume-evidence-" + command.operationId().value()),
                    command.organizationId(), command.runId(), null, null, null, null, null,
                    null, null, null, "RUN_RESUME_REAUTHORIZATION_BOUNDARY",
                    "stale execution, delegation, policy and approval facts were invalidated;"
                            + " fresh routing and authorization are required",
                    command.observedAt(), EvidenceStatus.EVIDENCE_GAP,
                    "RESUME_REAUTH_REQUIRED", null));
            // Advances the canonical Run cursor without changing its lifecycle.
            RuntimeStateRepository.applyEventOnConnection(connection, event);
            return new InvalidationResult(true, "CONTINUATION_FACTS_INVALIDATED", eventId,
                    executionLeaseCount, delegationCount, approvalCount, policyLeaseCount,
                    agentCount);
        });
    }

    public MutationResult complete(CompletionCommand command) {
        Objects.requireNonNull(command, "continuation completion must not be null");
        String safeResult = safeResult(command.resultJson());
        return SqliteTransaction.execute(database, connection -> {
            Operation current = findOnConnection(connection, command.operationId(),
                    command.organizationId(), command.runId());
            if (current == null) return MutationResult.rejected("CONTINUATION_OPERATION_NOT_FOUND");
            if (current.status() == OperationStatus.COMPLETED) {
                return new MutationResult(true, current, "CONTINUATION_ALREADY_COMPLETED");
            }
            if (current.status() != OperationStatus.CLAIMED
                    || !current.ownerToken().equals(command.ownerToken())) {
                return MutationResult.rejected("CONTINUATION_OWNER_NOT_ACTIVE");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE run_continuation_operations
                       SET status = 'COMPLETED', result_json = ?, reason_code = ?,
                           updated_at = ?, version = version + 1
                     WHERE operation_id = ? AND organization_id = ? AND run_id = ?
                       AND status = 'CLAIMED' AND owner_token = ? AND version = ?
                    """)) {
                statement.setString(1, safeResult);
                statement.setString(2, command.reasonCode());
                statement.setLong(3, command.completedAt().toEpochMilli());
                statement.setString(4, command.operationId().value());
                statement.setString(5, command.organizationId().value());
                statement.setString(6, command.runId().value());
                statement.setString(7, command.ownerToken());
                statement.setLong(8, current.version());
                if (statement.executeUpdate() != 1) {
                    return MutationResult.rejected("CONTINUATION_VERSION_CONFLICT");
                }
            }
            return new MutationResult(true, findOnConnection(connection, command.operationId(),
                    command.organizationId(), command.runId()), "CONTINUATION_COMPLETED");
        });
    }

    public MutationResult reject(RejectionCommand command) {
        Objects.requireNonNull(command, "continuation rejection must not be null");
        return SqliteTransaction.execute(database, connection -> {
            Operation current = findOnConnection(connection, command.operationId(),
                    command.organizationId(), command.runId());
            if (current == null) return MutationResult.rejected("CONTINUATION_OPERATION_NOT_FOUND");
            if (current.status() == OperationStatus.REJECTED) {
                return new MutationResult(true, current, "CONTINUATION_ALREADY_REJECTED");
            }
            if (current.status() != OperationStatus.CLAIMED
                    || !current.ownerToken().equals(command.ownerToken())) {
                return MutationResult.rejected("CONTINUATION_OWNER_NOT_ACTIVE");
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE run_continuation_operations
                       SET status = 'REJECTED', reason_code = ?, updated_at = ?, version = version + 1
                     WHERE operation_id = ? AND organization_id = ? AND run_id = ?
                       AND status = 'CLAIMED' AND owner_token = ? AND version = ?
                    """)) {
                statement.setString(1, command.reasonCode());
                statement.setLong(2, command.rejectedAt().toEpochMilli());
                statement.setString(3, command.operationId().value());
                statement.setString(4, command.organizationId().value());
                statement.setString(5, command.runId().value());
                statement.setString(6, command.ownerToken());
                statement.setLong(7, current.version());
                if (statement.executeUpdate() != 1) {
                    return MutationResult.rejected("CONTINUATION_VERSION_CONFLICT");
                }
            }
            return new MutationResult(true, findOnConnection(connection, command.operationId(),
                    command.organizationId(), command.runId()), command.reasonCode());
        });
    }

    private static int updateDelegations(Connection connection, InvalidationCommand command)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE delegation_leases
                   SET status = 'REVOKED', reason = 'RESUME_REAUTH_REQUIRED', version = version + 1
                 WHERE organization_id = ? AND run_id = ? AND status = 'ACTIVE'
                """)) {
            statement.setString(1, command.organizationId().value());
            statement.setString(2, command.runId().value());
            return statement.executeUpdate();
        }
    }

    private static int invalidateApprovals(Connection connection, InvalidationCommand command)
            throws SQLException {
        int count;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE approval_requests
                   SET status = 'DENIED', revoked_at = ?, revoked_by = ?,
                       revocation_reason = ?
                 WHERE organization_id = ? AND run_id = ?
                   AND status IN ('WAITING', 'ALLOWED_ONCE')
                """)) {
            statement.setLong(1, command.observedAt().toEpochMilli());
            statement.setString(2, "system:run-resume");
            statement.setString(3, "RESUME_REAUTH_REQUIRED");
            statement.setString(4, command.organizationId().value());
            statement.setString(5, command.runId().value());
            count = statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE policy_decisions
                   SET effect = 'DENY', reason = ?, human_principal = ?, decided_at = ?
                 WHERE organization_id = ? AND run_id = ?
                   AND decision_id IN (
                       SELECT decision_id FROM approval_requests
                        WHERE organization_id = ? AND run_id = ?
                          AND revoked_by = 'system:run-resume'
                          AND revocation_reason = ?)
                """)) {
            statement.setString(1, "RESUME_REAUTH_REQUIRED");
            statement.setString(2, "system:run-resume");
            statement.setLong(3, command.observedAt().toEpochMilli());
            statement.setString(4, command.organizationId().value());
            statement.setString(5, command.runId().value());
            statement.setString(6, command.organizationId().value());
            statement.setString(7, command.runId().value());
            statement.setString(8, "RESUME_REAUTH_REQUIRED");
            statement.executeUpdate();
        }
        return count;
    }

    private static int invalidatePolicyLeases(Connection connection,
                                              InvalidationCommand command) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE policy_leases
                   SET decision = 'DENY'
                 WHERE organization_id = ? AND run_id = ? AND decision = 'ALLOW'
                """)) {
            statement.setString(1, command.organizationId().value());
            statement.setString(2, command.runId().value());
            return statement.executeUpdate();
        }
    }

    private static int invalidateExecutionLeases(Connection connection,
                                                 InvalidationCommand command,
                                                 long sequence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_execution_lease_facts
                   SET status = 'REVOKED', revoked_at = ?, version = version + 1,
                       last_event_sequence = ?, reason_code = 'RESUME_REAUTH_REQUIRED',
                       updated_at = ?
                 WHERE organization_id = ? AND run_id = ?
                   AND status IN ('ISSUED', 'ACTIVE')
                """)) {
            statement.setLong(1, command.observedAt().toEpochMilli());
            statement.setLong(2, sequence);
            statement.setLong(3, command.observedAt().toEpochMilli());
            statement.setString(4, command.organizationId().value());
            statement.setString(5, command.runId().value());
            return statement.executeUpdate();
        }
    }

    private static int interruptAgents(Connection connection, InvalidationCommand command,
                                       long sequence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_agent_instance_state_facts
                   SET status = 'INTERRUPTED', version = version + 1,
                       last_event_sequence = ?, reason_code = 'RESUME_REAUTH_REQUIRED',
                       updated_at = ?
                 WHERE organization_id = ? AND run_id = ?
                   AND status IN ('CREATED', 'RUNNING')
                """)) {
            statement.setLong(1, sequence);
            statement.setLong(2, command.observedAt().toEpochMilli());
            statement.setString(3, command.organizationId().value());
            statement.setString(4, command.runId().value());
            return statement.executeUpdate();
        }
    }

    private static Scope findScopeOnConnection(Connection connection, StableId organizationId,
                                               StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT run.mission_id, mission.resource_space_id, mission.policy_set_id
                  FROM control_plane_runs run
                  JOIN mission_specs mission ON mission.mission_id = run.mission_id
                 WHERE run.organization_id = ? AND run.run_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new Scope(new StableId(rows.getString("mission_id")),
                        new StableId(rows.getString("resource_space_id")),
                        new StableId(rows.getString("policy_set_id")));
            }
        }
    }

    private static Operation findByScopeKeyOnConnection(Connection connection,
                                                        StableId organizationId, StableId runId,
                                                        String idempotencyKey) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE organization_id = ? AND run_id = ? AND idempotency_key = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, idempotencyKey);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static Operation findOnConnection(Connection connection, StableId operationId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE operation_id = ?")) {
            statement.setString(1, operationId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static Operation findOnConnection(Connection connection, StableId operationId,
                                               StableId organizationId, StableId runId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE operation_id = ? AND organization_id = ? AND run_id = ?")) {
            statement.setString(1, operationId.value());
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static String selectSql() {
        return """
                SELECT operation_id, organization_id, run_id, checkpoint_id,
                       idempotency_key, request_fingerprint, owner_token, status,
                       result_json, reason_code, created_at, updated_at, version
                  FROM run_continuation_operations
                """;
    }

    private static Operation read(ResultSet rows) throws SQLException {
        return new Operation(new StableId(rows.getString("operation_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("checkpoint_id")),
                rows.getString("idempotency_key"), rows.getString("request_fingerprint"),
                rows.getString("owner_token"),
                OperationStatus.valueOf(rows.getString("status")),
                rows.getString("result_json"), rows.getString("reason_code"),
                Instant.ofEpochMilli(rows.getLong("created_at")),
                Instant.ofEpochMilli(rows.getLong("updated_at")), rows.getLong("version"));
    }

    private static String safeResult(String value) {
        String result = Objects.requireNonNull(value, "continuation result must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 4000) {
            throw new IllegalArgumentException("continuation result is invalid");
        }
        return result;
    }

    private static void requireScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 256) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    private static Instant checkedTime(Instant value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.toEpochMilli() < 0) throw new IllegalArgumentException(field + " must not be negative");
        return value;
    }

    private record Scope(StableId missionId, StableId resourceSpaceId, StableId policySetId) {
    }

    public enum OperationStatus { CLAIMED, COMPLETED, REJECTED }

    public record Operation(StableId operationId, StableId organizationId, StableId runId,
                            StableId checkpointId, String idempotencyKey,
                            String requestFingerprint, String ownerToken, OperationStatus status,
                            String resultJson, String reasonCode, Instant createdAt,
                            Instant updatedAt, long version) {
        public Operation {
            operationId = Objects.requireNonNull(operationId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            checkpointId = Objects.requireNonNull(checkpointId);
            idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
            requestFingerprint = requireText(requestFingerprint, "requestFingerprint");
            ownerToken = requireText(ownerToken, "ownerToken");
            status = Objects.requireNonNull(status);
            createdAt = checkedTime(createdAt, "createdAt");
            updatedAt = checkedTime(updatedAt, "updatedAt");
            if (version < 0) throw new IllegalArgumentException("continuation version must not be negative");
        }
    }

    public record ClaimCommand(StableId operationId, StableId organizationId, StableId runId,
                               StableId checkpointId, String idempotencyKey,
                               String requestFingerprint, String ownerToken,
                               Instant requestedAt) {
        public ClaimCommand {
            operationId = Objects.requireNonNull(operationId);
            requireScope(organizationId, runId);
            checkpointId = Objects.requireNonNull(checkpointId);
            idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
            requestFingerprint = requireText(requestFingerprint, "requestFingerprint");
            ownerToken = requireText(ownerToken, "ownerToken");
            requestedAt = checkedTime(requestedAt, "requestedAt");
        }
    }

    public enum ClaimOutcome { CLAIMED, IDEMPOTENT, IN_PROGRESS, CONFLICT }

    public record ClaimResult(ClaimOutcome outcome, Operation operation, String reasonCode) {
        public ClaimResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = requireText(reasonCode, "reasonCode");
        }

        static ClaimResult claimed(Operation operation) {
            return new ClaimResult(ClaimOutcome.CLAIMED, Objects.requireNonNull(operation),
                    "CONTINUATION_CLAIMED");
        }

        static ClaimResult idempotent(Operation operation) {
            return new ClaimResult(ClaimOutcome.IDEMPOTENT, Objects.requireNonNull(operation),
                    "CONTINUATION_ALREADY_SETTLED");
        }

        static ClaimResult inProgress(Operation operation) {
            return new ClaimResult(ClaimOutcome.IN_PROGRESS, Objects.requireNonNull(operation),
                    "CONTINUATION_OWNER_ACTIVE");
        }

        static ClaimResult conflict(String code) {
            return new ClaimResult(ClaimOutcome.CONFLICT, null, code);
        }
    }

    public record InvalidationCommand(StableId operationId, StableId organizationId,
                                      StableId runId, String ownerToken, Instant observedAt) {
        public InvalidationCommand {
            operationId = Objects.requireNonNull(operationId);
            requireScope(organizationId, runId);
            ownerToken = requireText(ownerToken, "ownerToken");
            observedAt = checkedTime(observedAt, "observedAt");
        }
    }

    public record InvalidationResult(boolean accepted, String reasonCode, StableId eventId,
                                     int executionLeasesInvalidated, int delegationsInvalidated,
                                     int approvalsInvalidated, int policyLeasesInvalidated,
                                     int agentInstancesInterrupted) {
        public InvalidationResult {
            reasonCode = requireText(reasonCode, "reasonCode");
            if (!accepted && eventId != null) {
                throw new IllegalArgumentException("rejected invalidation must not have event id");
            }
        }

        static InvalidationResult rejected(String code) {
            return new InvalidationResult(false, code, null, 0, 0, 0, 0, 0);
        }
    }

    public record CompletionCommand(StableId operationId, StableId organizationId,
                                    StableId runId, String ownerToken, String resultJson,
                                    String reasonCode, Instant completedAt) {
        public CompletionCommand {
            operationId = Objects.requireNonNull(operationId);
            requireScope(organizationId, runId);
            ownerToken = requireText(ownerToken, "ownerToken");
            resultJson = safeResult(resultJson);
            reasonCode = requireText(reasonCode, "reasonCode");
            completedAt = checkedTime(completedAt, "completedAt");
        }
    }

    public record RejectionCommand(StableId operationId, StableId organizationId,
                                   StableId runId, String ownerToken, String reasonCode,
                                   Instant rejectedAt) {
        public RejectionCommand {
            operationId = Objects.requireNonNull(operationId);
            requireScope(organizationId, runId);
            ownerToken = requireText(ownerToken, "ownerToken");
            reasonCode = requireText(reasonCode, "reasonCode");
            rejectedAt = checkedTime(rejectedAt, "rejectedAt");
        }
    }

    public record MutationResult(boolean accepted, Operation operation, String reasonCode) {
        public MutationResult {
            reasonCode = requireText(reasonCode, "reasonCode");
        }

        static MutationResult rejected(String code) {
            return new MutationResult(false, null, code);
        }
    }

    public static final class RepositoryException extends IllegalStateException {
        public RepositoryException(String code, String message) {
            super(code + ": " + message);
        }
    }
}
