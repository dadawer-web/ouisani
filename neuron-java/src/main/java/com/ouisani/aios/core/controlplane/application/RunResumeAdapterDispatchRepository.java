package com.ouisani.aios.core.controlplane.application;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite source of truth for the external read-only Adapter dispatch boundary. */
public final class RunResumeAdapterDispatchRepository {

    private final SqliteConnectionFactory database;

    public RunResumeAdapterDispatchRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunResumeAdapterDispatchFact> find(StableId organizationId, StableId runId,
                                                        StableId dispatchId) {
        Objects.requireNonNull(organizationId, "dispatch organization id must not be null");
        Objects.requireNonNull(runId, "dispatch run id must not be null");
        Objects.requireNonNull(dispatchId, "dispatch id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ? AND dispatch_id = ?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, dispatchId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readVerified(rows)) : Optional.empty();
                }
            }
        });
    }

    public Optional<RunResumeAdapterDispatchFact> findByLease(StableId organizationId,
                                                               StableId runId,
                                                               StableId resumeLeaseId) {
        Objects.requireNonNull(organizationId, "dispatch organization id must not be null");
        Objects.requireNonNull(runId, "dispatch run id must not be null");
        Objects.requireNonNull(resumeLeaseId, "dispatch resume lease id must not be null");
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

    /** Returns dispatch facts in stable order for one organization/run scope. */
    public List<RunResumeAdapterDispatchFact> findByRun(StableId organizationId,
                                                         StableId runId) {
        Objects.requireNonNull(organizationId, "dispatch organization id must not be null");
        Objects.requireNonNull(runId, "dispatch run id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunResumeAdapterDispatchFact> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " WHERE organization_id = ? AND run_id = ?"
                    + " ORDER BY dispatched_at, dispatch_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readVerified(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /** Inserts a reservation after the journal has written its dispatch event. */
    static RunControlJournal.AppendResult insertOnConnection(Connection connection,
                                                               RunResumeAdapterDispatchFact dispatch,
                                                               long eventSequence)
            throws SQLException {
        if (eventSequence <= 0) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_DISPATCH_EVENT_SEQUENCE_INVALID");
        }
        if (dispatch.status() != RunResumeAdapterDispatchFact.Status.DISPATCHED) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_DISPATCH_STATUS_INVALID");
        }
        if (!dispatch.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_DISPATCH_CHECKSUM_MISMATCH");
        }
        RunResumeAdapterDispatchFact byId = findByIdOnConnection(connection, dispatch.dispatchId());
        if (byId != null) {
            return byId.equals(dispatch)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_DISPATCH_CONFLICT");
        }
        RunResumeAdapterDispatchFact byLease = findByLeaseOnConnection(connection,
                dispatch.organizationId(), dispatch.runId(), dispatch.resumeLeaseId());
        if (byLease != null) {
            return byLease.equals(dispatch)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_DISPATCH_LEASE_CONFLICT");
        }
        String admissionError = validateConsumedAdmission(connection, dispatch);
        if (admissionError != null) {
            return RunControlJournal.AppendResult.rejectedResult(admissionError);
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_resume_adapter_dispatches(
                    dispatch_id, result_id, resume_lease_id, authorization_id, organization_id,
                    run_id, checkpoint_id, node_id, action_id, agent_instance_id,
                    assignment_lease_id, executor_id, adapter_type, action_digest,
                    idempotency_key, status, dispatched_at, acknowledged_result_id,
                    acknowledged_at, checksum)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, dispatch.dispatchId().value());
            statement.setString(2, dispatch.resultId().value());
            statement.setString(3, dispatch.resumeLeaseId().value());
            statement.setString(4, dispatch.authorizationId().value());
            statement.setString(5, dispatch.organizationId().value());
            statement.setString(6, dispatch.runId().value());
            statement.setString(7, dispatch.checkpointId().value());
            statement.setString(8, dispatch.nodeId().value());
            nullable(statement, 9, dispatch.actionId());
            statement.setString(10, dispatch.agentInstanceId().value());
            statement.setString(11, dispatch.assignmentLeaseId().value());
            statement.setString(12, dispatch.executorId().value());
            statement.setString(13, dispatch.adapterType());
            statement.setString(14, dispatch.actionDigest());
            statement.setString(15, dispatch.idempotencyKey());
            statement.setString(16, dispatch.status().name());
            statement.setLong(17, dispatch.dispatchedAt().toEpochMilli());
            nullable(statement, 18, dispatch.acknowledgedResultId());
            if (dispatch.acknowledgedAt() == null) statement.setNull(19, java.sql.Types.INTEGER);
            else statement.setLong(19, dispatch.acknowledgedAt().toEpochMilli());
            statement.setString(20, dispatch.checksum());
            statement.executeUpdate();
        } catch (SQLException failure) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_DISPATCH_WRITE_REJECTED");
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    /** Acknowledges a result fact in the same transaction that writes that result. */
    static RunControlJournal.AppendResult acknowledgeOnConnection(Connection connection,
                                                                    RunResumeResultFact result,
                                                                    RunResumeAdapterDispatchFact acknowledged)
            throws SQLException {
        if (acknowledged.status() != RunResumeAdapterDispatchFact.Status.ACKNOWLEDGED) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_ACK_STATUS_INVALID");
        }
        if (!acknowledged.checksumMatches()) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_ACK_CHECKSUM_MISMATCH");
        }
        if (!acknowledged.organizationId().equals(result.organizationId())
                || !acknowledged.runId().equals(result.runId())
                || !acknowledged.resultId().equals(result.resultId())
                || !acknowledged.resumeLeaseId().equals(result.resumeLeaseId())) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_ACK_BINDING_MISMATCH");
        }
        if (!resultExistsOnConnection(connection, result)) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_ACK_RESULT_NOT_FOUND");
        }
        RunResumeAdapterDispatchFact current = findByIdOnConnection(connection,
                acknowledged.dispatchId());
        if (current == null) {
            return RunControlJournal.AppendResult.rejectedResult(
                    "RESUME_ADAPTER_DISPATCH_NOT_FOUND");
        }
        if (current.status() == RunResumeAdapterDispatchFact.Status.ACKNOWLEDGED) {
            return current.equals(acknowledged)
                    ? RunControlJournal.AppendResult.acceptedResult()
                    : RunControlJournal.AppendResult.rejectedResult(
                            "RESUME_ADAPTER_ACK_CONFLICT");
        }
        if (!current.equals(acknowledged)) {
            // equals() includes the status and acknowledgement fields.  The
            // fields below are compared explicitly so an ACK may update only
            // the two expected acknowledgement columns.
            if (!sameReservation(current, acknowledged)) {
                return RunControlJournal.AppendResult.rejectedResult(
                        "RESUME_ADAPTER_ACK_BINDING_MISMATCH");
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE run_resume_adapter_dispatches
                   SET status = ?, acknowledged_result_id = ?, acknowledged_at = ?, checksum = ?
                 WHERE dispatch_id = ? AND status = 'DISPATCHED' AND checksum = ?
                """)) {
            statement.setString(1, acknowledged.status().name());
            statement.setString(2, acknowledged.acknowledgedResultId().value());
            statement.setLong(3, acknowledged.acknowledgedAt().toEpochMilli());
            statement.setString(4, acknowledged.checksum());
            statement.setString(5, acknowledged.dispatchId().value());
            statement.setString(6, current.checksum());
            if (statement.executeUpdate() != 1) {
                return RunControlJournal.AppendResult.rejectedResult(
                        "RESUME_ADAPTER_ACK_CONFLICT");
            }
        }
        return RunControlJournal.AppendResult.acceptedResult();
    }

    private static boolean sameReservation(RunResumeAdapterDispatchFact left,
                                           RunResumeAdapterDispatchFact right) {
        return left.dispatchId().equals(right.dispatchId())
                && left.resultId().equals(right.resultId())
                && left.resumeLeaseId().equals(right.resumeLeaseId())
                && left.authorizationId().equals(right.authorizationId())
                && left.organizationId().equals(right.organizationId())
                && left.runId().equals(right.runId())
                && left.checkpointId().equals(right.checkpointId())
                && left.nodeId().equals(right.nodeId())
                && Objects.equals(left.actionId(), right.actionId())
                && left.agentInstanceId().equals(right.agentInstanceId())
                && left.assignmentLeaseId().equals(right.assignmentLeaseId())
                && left.executorId().equals(right.executorId())
                && left.adapterType().equals(right.adapterType())
                && left.actionDigest().equals(right.actionDigest())
                && left.idempotencyKey().equals(right.idempotencyKey())
                && left.dispatchedAt().equals(right.dispatchedAt());
    }

    private static String validateConsumedAdmission(Connection connection,
                                                    RunResumeAdapterDispatchFact dispatch)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT c.consumption_id, c.resume_lease_id, c.authorization_id,
                       c.organization_id, c.run_id, c.agent_instance_id,
                       c.assignment_lease_id, c.action_digest, c.idempotency_key,
                       c.consumed_by, c.consumed_at, c.checksum,
                       l.status, l.checksum AS lease_checksum, l.checkpoint_id, l.node_id,
                       l.executor_id, l.agent_instance_id AS lease_agent_instance_id,
                       l.assignment_lease_id AS lease_assignment_lease_id
                  FROM run_resume_lease_consumptions c
                  JOIN run_resume_leases l ON l.resume_lease_id = c.resume_lease_id
                 WHERE c.organization_id = ? AND c.run_id = ? AND c.resume_lease_id = ?
                """)) {
            statement.setString(1, dispatch.organizationId().value());
            statement.setString(2, dispatch.runId().value());
            statement.setString(3, dispatch.resumeLeaseId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return "RESUME_ADAPTER_DISPATCH_ADMISSION_REQUIRED";
                if (!"CONSUMED".equals(rows.getString("status"))) {
                    return "RESUME_ADAPTER_DISPATCH_LEASE_NOT_CONSUMED";
                }
                RunResumeLeaseConsumption consumption = new RunResumeLeaseConsumption(
                        new StableId(rows.getString("consumption_id")),
                        new StableId(rows.getString("resume_lease_id")),
                        new StableId(rows.getString("authorization_id")),
                        new StableId(rows.getString("organization_id")),
                        new StableId(rows.getString("run_id")),
                        new StableId(rows.getString("agent_instance_id")),
                        new StableId(rows.getString("assignment_lease_id")),
                        rows.getString("action_digest"), rows.getString("idempotency_key"),
                        rows.getString("consumed_by"), Instant.ofEpochMilli(rows.getLong("consumed_at")),
                        rows.getString("checksum"));
                if (!consumption.checksumMatches()
                        || !consumption.authorizationId().equals(dispatch.authorizationId())
                        || !consumption.organizationId().equals(dispatch.organizationId())
                        || !consumption.runId().equals(dispatch.runId())
                        || !consumption.agentInstanceId().equals(dispatch.agentInstanceId())
                        || !consumption.assignmentLeaseId().equals(dispatch.assignmentLeaseId())
                        || !consumption.actionDigest().equals(dispatch.actionDigest())
                        || !consumption.idempotencyKey().equals(dispatch.idempotencyKey())
                        || !dispatch.checkpointId().value().equals(rows.getString("checkpoint_id"))
                        || !dispatch.nodeId().value().equals(rows.getString("node_id"))
                        || !dispatch.executorId().value().equals(rows.getString("executor_id"))
                        || !dispatch.agentInstanceId().value()
                        .equals(rows.getString("lease_agent_instance_id"))
                        || !dispatch.assignmentLeaseId().value()
                        .equals(rows.getString("lease_assignment_lease_id"))) {
                    return "RESUME_ADAPTER_DISPATCH_ADMISSION_BINDING_MISMATCH";
                }
                if (rows.getString("lease_checksum") == null
                        || rows.getString("lease_checksum").isBlank()) {
                    return "RESUME_ADAPTER_DISPATCH_LEASE_CHECKSUM_MISSING";
                }
                return null;
            }
        }
    }

    private static boolean resultExistsOnConnection(Connection connection,
                                                    RunResumeResultFact result) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM run_resume_result_facts
                 WHERE result_id = ? AND organization_id = ? AND run_id = ?
                """)) {
            statement.setString(1, result.resultId().value());
            statement.setString(2, result.organizationId().value());
            statement.setString(3, result.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static RunResumeAdapterDispatchFact findByIdOnConnection(Connection connection,
                                                                       StableId dispatchId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectSql()
                + " WHERE dispatch_id = ?")) {
            statement.setString(1, dispatchId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readVerified(rows) : null;
            }
        }
    }

    private static RunResumeAdapterDispatchFact findByLeaseOnConnection(Connection connection,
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
                SELECT dispatch_id, result_id, resume_lease_id, authorization_id,
                       organization_id, run_id, checkpoint_id, node_id, action_id,
                       agent_instance_id, assignment_lease_id, executor_id, adapter_type,
                       action_digest, idempotency_key, status, dispatched_at,
                       acknowledged_result_id, acknowledged_at, checksum
                  FROM run_resume_adapter_dispatches
                """;
    }

    private static RunResumeAdapterDispatchFact readVerified(ResultSet rows) throws SQLException {
        long acknowledgedEpoch = rows.getLong("acknowledged_at");
        Long acknowledgedAt = rows.wasNull() ? null : acknowledgedEpoch;
        RunResumeAdapterDispatchFact fact = new RunResumeAdapterDispatchFact(
                new StableId(rows.getString("dispatch_id")), new StableId(rows.getString("result_id")),
                new StableId(rows.getString("resume_lease_id")),
                new StableId(rows.getString("authorization_id")),
                new StableId(rows.getString("organization_id")), new StableId(rows.getString("run_id")),
                new StableId(rows.getString("checkpoint_id")), new StableId(rows.getString("node_id")),
                nullableId(rows.getString("action_id")), new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("assignment_lease_id")),
                new StableId(rows.getString("executor_id")), rows.getString("adapter_type"),
                rows.getString("action_digest"), rows.getString("idempotency_key"),
                RunResumeAdapterDispatchFact.Status.valueOf(rows.getString("status")),
                Instant.ofEpochMilli(rows.getLong("dispatched_at")),
                nullableId(rows.getString("acknowledged_result_id")),
                acknowledgedAt == null ? null : Instant.ofEpochMilli(acknowledgedAt),
                rows.getString("checksum"));
        if (!fact.checksumMatches()) {
            throw new RepositoryException("RESUME_ADAPTER_DISPATCH_CHECKSUM_MISMATCH");
        }
        return fact;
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
