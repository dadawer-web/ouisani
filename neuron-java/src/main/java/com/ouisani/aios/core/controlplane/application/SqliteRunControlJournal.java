package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * SQLite implementation of the Run control journal.  Timeline and evidence
 * rows are committed in one transaction; evidence intentionally carries a
 * gap marker when no source reference exists yet.
 */
public final class SqliteRunControlJournal implements RunControlJournal {

    private final SqliteConnectionFactory database;
    private final RuntimeAgentLeaseRepository runtimeAgentLeases;

    public SqliteRunControlJournal(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        this.runtimeAgentLeases = new RuntimeAgentLeaseRepository(database);
    }

    /** The composition-owned durable lease boundary used by health monitoring. */
    public RuntimeAgentLeaseRepository runtimeAgentLeases() {
        return runtimeAgentLeases;
    }

    @Override
    public synchronized long nextSequence(StableId organizationId, StableId runId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COALESCE(MAX(sequence), 0) FROM timeline_events "
                            + "WHERE organization_id=? AND run_id=?")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getLong(1) + 1 : 1;
                }
            }
        });
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunCheckpoint checkpoint) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        if (checkpoint == null) return append(event, evidence);
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(checkpoint.organizationId())
                || !event.runId().equals(checkpoint.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, checkpoint);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult(failure.getMessage() == null
                    ? "JOURNAL_WRITE_REJECTED" : failure.getMessage());
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeAuthorization authorization) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(authorization, "resume authorization must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(authorization.organizationId())
                || !event.runId().equals(authorization.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, authorization);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeLease lease) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(lease, "resume lease must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(lease.organizationId())
                || !event.runId().equals(lease.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, lease);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeLeaseConsumption consumption) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(consumption, "resume lease consumption must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(consumption.organizationId())
                || !event.runId().equals(consumption.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, consumption);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeResultFact result) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(result, "resume result fact must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(result.organizationId())
                || !event.runId().equals(result.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, result);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeAdapterDispatchFact dispatch) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(dispatch, "resume adapter dispatch must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(dispatch.organizationId())
                || !event.runId().equals(dispatch.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, dispatch);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeAdapterDispatchResolutionFact resolution) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(resolution, "dispatch resolution must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(resolution.organizationId())
                || !event.runId().equals(resolution.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, resolution);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    @Override
    public synchronized AppendResult append(EventEnvelope event, EvidenceRecord evidence,
                                             RunResumeResultFact result,
                                             RunResumeAdapterDispatchFact dispatch) {
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        Objects.requireNonNull(result, "resume result fact must not be null");
        Objects.requireNonNull(dispatch, "resume adapter dispatch must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())
                || !event.organizationId().equals(result.organizationId())
                || !event.runId().equals(result.runId())
                || !event.organizationId().equals(dispatch.organizationId())
                || !event.runId().equals(dispatch.runId())) {
            return AppendResult.rejectedResult("JOURNAL_SCOPE_MISMATCH");
        }
        try {
            SqliteTransaction.execute(database, connection -> {
                appendOnConnection(connection, event, evidence, result, dispatch);
                return null;
            });
            return AppendResult.acceptedResult();
        } catch (JournalException failure) {
            return AppendResult.rejectedResult(failure.code);
        } catch (RuntimeException failure) {
            return AppendResult.rejectedResult("JOURNAL_WRITE_REJECTED");
        }
    }

    /**
     * Appends timeline, outbox, evidence and derived Run status on a caller-owned
     * transaction.  This is intentionally package-private: canonical Mission
     * acceptance uses it to commit the Mission status and Run facts together.
     */
    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence) throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, null, null, null);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunCheckpoint checkpoint)
            throws SQLException {
        appendOnConnection(connection, event, evidence, checkpoint, null, null, null, null);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunResumeAuthorization authorization)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, authorization, null, null, null);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunResumeLease lease)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, lease, null, null);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunResumeLeaseConsumption consumption)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, null, consumption, null);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunResumeResultFact result)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, null, null, result);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunResumeAdapterDispatchFact dispatch)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, null, null, null, dispatch,
                null);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence,
                                   RunResumeAdapterDispatchResolutionFact resolution)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, null, null, null, null,
                resolution);
    }

    static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                   EvidenceRecord evidence, RunResumeResultFact result,
                                   RunResumeAdapterDispatchFact dispatch)
            throws SQLException {
        appendOnConnection(connection, event, evidence, null, null, null, null, result, dispatch,
                null);
    }

    private static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                           EvidenceRecord evidence, RunCheckpoint checkpoint,
                                           RunResumeAuthorization authorization,
                                           RunResumeLease lease,
                                           RunResumeLeaseConsumption consumption,
                                           RunResumeResultFact result)
            throws SQLException {
        appendOnConnection(connection, event, evidence, checkpoint, authorization, lease,
                consumption, result, null, null);
    }

    private static void appendOnConnection(java.sql.Connection connection, EventEnvelope event,
                                           EvidenceRecord evidence, RunCheckpoint checkpoint,
                                           RunResumeAuthorization authorization,
                                           RunResumeLease lease,
                                            RunResumeLeaseConsumption consumption,
                                            RunResumeResultFact result,
                                            RunResumeAdapterDispatchFact dispatch,
                                            RunResumeAdapterDispatchResolutionFact resolution)
            throws SQLException {
        Objects.requireNonNull(connection, "SQLite connection must not be null");
        Objects.requireNonNull(event, "control event must not be null");
        Objects.requireNonNull(evidence, "control evidence must not be null");
        if (!event.organizationId().equals(evidence.organizationId())
                || !event.runId().equals(evidence.runId())) {
            throw new JournalException("JOURNAL_SCOPE_MISMATCH");
        }
        long expected = maxSequence(connection, event.organizationId(), event.runId()) + 1;
        if (event.sequence() != expected) {
            throw new JournalException("RUN_SEQUENCE_CONFLICT");
        }
        insertTimeline(connection, event);
        insertOutbox(connection, event);
        insertEvidence(connection, evidence);
        if (checkpoint != null) {
            if (!event.organizationId().equals(checkpoint.organizationId())
                    || !event.runId().equals(checkpoint.runId())) {
                throw new JournalException("CHECKPOINT_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult checkpointResult = RunCheckpointRepository
                    .insertOnConnection(connection, checkpoint, event.sequence());
            if (!checkpointResult.accepted()) {
                throw new JournalException(checkpointResult.reasonCode());
            }
        }
        if (authorization != null) {
            if (!event.organizationId().equals(authorization.organizationId())
                    || !event.runId().equals(authorization.runId())) {
                throw new JournalException("RESUME_AUTHORIZATION_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult authorizationResult = RunResumeAuthorizationRepository
                    .insertOnConnection(connection, authorization, event.sequence());
            if (!authorizationResult.accepted()) {
                throw new JournalException(authorizationResult.reasonCode());
            }
        }
        if (lease != null) {
            if (!event.organizationId().equals(lease.organizationId())
                    || !event.runId().equals(lease.runId())) {
                throw new JournalException("RESUME_LEASE_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult leaseResult = RunResumeLeaseRepository
                    .insertOnConnection(connection, lease, event.sequence());
            if (!leaseResult.accepted()) {
                throw new JournalException(leaseResult.reasonCode());
            }
        }
        if (consumption != null) {
            if (!event.organizationId().equals(consumption.organizationId())
                    || !event.runId().equals(consumption.runId())) {
                throw new JournalException("RESUME_LEASE_CONSUMPTION_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult consumptionResult = RunResumeLeaseRepository
                    .consumeOnConnection(connection, consumption, event.sequence());
            if (!consumptionResult.accepted()) {
                throw new JournalException(consumptionResult.reasonCode());
            }
        }
        if (result != null) {
            if (!event.organizationId().equals(result.organizationId())
                    || !event.runId().equals(result.runId())) {
                throw new JournalException("RESUME_RESULT_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult resultWrite = RunResumeResultRepository
                    .insertOnConnection(connection, result, event.sequence());
            if (!resultWrite.accepted()) {
                throw new JournalException(resultWrite.reasonCode());
            }
        }
        if (dispatch != null) {
            if (!event.organizationId().equals(dispatch.organizationId())
                    || !event.runId().equals(dispatch.runId())) {
                throw new JournalException("RESUME_ADAPTER_DISPATCH_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult dispatchWrite;
            if (dispatch.status() == RunResumeAdapterDispatchFact.Status.DISPATCHED) {
                dispatchWrite = RunResumeAdapterDispatchRepository.insertOnConnection(
                        connection, dispatch, event.sequence());
            } else if (result != null) {
                dispatchWrite = RunResumeAdapterDispatchRepository.acknowledgeOnConnection(
                        connection, result, dispatch);
            } else {
                dispatchWrite = RunControlJournal.AppendResult.rejectedResult(
                        "RESUME_ADAPTER_ACK_RESULT_REQUIRED");
            }
            if (!dispatchWrite.accepted()) {
                throw new JournalException(dispatchWrite.reasonCode());
            }
        }
        if (resolution != null) {
            if (!event.organizationId().equals(resolution.organizationId())
                    || !event.runId().equals(resolution.runId())) {
                throw new JournalException("RESUME_ADAPTER_RESOLUTION_SCOPE_MISMATCH");
            }
            RunControlJournal.AppendResult resolutionWrite =
                    RunResumeAdapterDispatchResolutionRepository.insertOnConnection(
                            connection, resolution, event.sequence());
            if (!resolutionWrite.accepted()) {
                throw new JournalException(resolutionWrite.reasonCode());
            }
        }
        upsertRunStatus(connection, event);
    }

    static long nextSequenceOnConnection(java.sql.Connection connection,
                                         StableId organizationId, StableId runId)
            throws SQLException {
        return maxSequence(connection, organizationId, runId) + 1;
    }

    static Optional<EventEnvelope> findEventOnConnection(java.sql.Connection connection,
                                                          StableId eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT event_id, schema_version, event_type, sequence, event_timestamp, "
                        + "trace_id, organization_id, executor_id, agent_profile_id, "
                        + "agent_instance_id, resource_space_id, mission_id, run_id, node_id, "
                        + "policy_set_id, payload_json FROM timeline_events WHERE event_id=?")) {
            statement.setString(1, eventId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(readEvent(rows)) : Optional.empty();
            }
        }
    }

    Optional<EventEnvelope> findEvent(StableId eventId) {
        Objects.requireNonNull(eventId, "event id must not be null");
        return SqliteTransaction.execute(database, connection ->
                findEventOnConnection(connection, eventId));
    }

    @Override
    public Optional<RuntimeAgentLeaseRepository.CallbackValidation> validateRuntimeCallback(
            RuntimeAgentLeaseRepository.Callback callback) {
        return Optional.of(runtimeAgentLeases.validateCallback(callback));
    }

    @Override
    public Optional<String> currentStatus(StableId organizationId, StableId runId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COALESCE(runtime_state.status, status_row.status, run.status)
                      FROM control_plane_runs run
                      LEFT JOIN runtime_run_state_facts runtime_state
                        ON runtime_state.run_id = run.run_id
                      LEFT JOIN control_plane_run_status status_row
                        ON status_row.run_id = run.run_id
                     WHERE run.organization_id = ? AND run.run_id = ?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(rows.getString(1)) : Optional.empty();
                }
            }
        });
    }

    /**
     * Applies the process-boundary rule once during server composition.  A
     * non-terminal run is made INTERRUPTED unless the last durable control
     * event proves that it had already reached PAUSED.  This is deliberately
     * not Resume: no adapter is started and no old lease or approval is reused.
     */
    @Override
    public void recoverAfterStartup() {
        SqliteTransaction.execute(database, connection -> {
            runtimeAgentLeases.recoverOnConnection(connection, Instant.now());
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT run.run_id, run.organization_id, run.mission_id,
                           mission.resource_space_id, mission.policy_set_id,
                           run.status AS base_status,
                           COALESCE(runtime_state.status, status_row.status) AS durable_status,
                           (SELECT payload_json FROM timeline_events event
                             WHERE event.run_id = run.run_id
                             ORDER BY event.sequence DESC LIMIT 1) AS latest_payload
                      FROM control_plane_runs run
                      JOIN mission_specs mission ON mission.mission_id = run.mission_id
                      LEFT JOIN runtime_run_state_facts runtime_state
                        ON runtime_state.run_id = run.run_id
                      LEFT JOIN control_plane_run_status status_row
                        ON status_row.run_id = run.run_id
                    """)) {
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String current = rows.getString("durable_status");
                        if (current == null) current = rows.getString("base_status");
                        StableId runId = new StableId(rows.getString("run_id"));
                        List<RunResumeLeaseInvalidationFact> invalidated =
                                isLeaseInvalidationCandidate(current)
                                        ? RunResumeLeaseRepository.invalidateIssuedOnConnection(
                                        connection,
                                        new StableId(rows.getString("organization_id")), runId,
                                        Instant.now())
                                        : List.of();
                        if (!isRestartNonTerminal(current)) continue;
                        if (recoveryBoundaryExists(connection, runId)) continue;
                        String recovered = "PAUSED".equals(
                                statusFromLatest(rows.getString("latest_payload")))
                                ? "PAUSED" : "INTERRUPTED";
                        recordRecoveryBoundary(connection, new RecoveryRun(
                                runId, new StableId(rows.getString("organization_id")),
                                new StableId(rows.getString("mission_id")),
                                new StableId(rows.getString("resource_space_id")),
                                new StableId(rows.getString("policy_set_id")),
                                current, recovered, invalidated.size()));
                    }
                }
            }
            return null;
        });
    }

    private static boolean recoveryBoundaryExists(java.sql.Connection connection, StableId runId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM run_recovery_boundaries WHERE run_id = ?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * Persists the restart decision, its timeline/outbox event and an explicit
     * evidence-gap record in the same transaction as the status transition.
     * The deterministic IDs make a repeated startup boundary idempotent, while
     * the boundary table prevents an already interrupted Run from being
     * rewritten on every server composition.
     */
    private static void recordRecoveryBoundary(java.sql.Connection connection, RecoveryRun run)
            throws SQLException {
        String suffix = stableRecoverySuffix(run.runId());
        StableId recoveryId = new StableId("recovery-" + suffix);
        StableId eventId = new StableId("recovery-event-" + suffix);
        StableId evidenceId = new StableId("recovery-evidence-" + suffix);
        long recoveredAt = System.currentTimeMillis();

        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO run_recovery_boundaries(
                    run_id, organization_id, recovery_id, previous_status,
                    effective_status, reason_code, recovered_at)
                VALUES (?, ?, ?, ?, ?, 'PROCESS_RESTART', ?)
                """)) {
            statement.setString(1, run.runId().value());
            statement.setString(2, run.organizationId().value());
            statement.setString(3, recoveryId.value());
            statement.setString(4, run.previousStatus());
            statement.setString(5, run.effectiveStatus());
            statement.setLong(6, recoveredAt);
            statement.executeUpdate();
        }

        long sequence = maxSequence(connection, run.organizationId(), run.runId()) + 1;
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0, eventId, ControlPlaneEvent.Type.RUN_PROGRESS,
                sequence, Instant.ofEpochMilli(recoveredAt), "recovery:" + recoveryId.value(),
                new EventPayload.Data("run.recovered", Map.of(
                        "phase", run.effectiveStatus(),
                        "previousPhase", run.previousStatus(),
                        "reasonCode", "PROCESS_RESTART",
                        "recoveryId", recoveryId.value(),
                        "invalidatedResumeLeases", Integer.toString(run.invalidatedLeaseCount()))),
                run.organizationId(), null, null, null, run.resourceSpaceId(),
                run.missionId(), run.runId(), null, run.policySetId());
        EvidenceRecord evidence = new EvidenceRecord(
                evidenceId, run.organizationId(), run.runId(), null, null, null, null,
                null, null, null, null, "RUN_RECOVERY",
                "restart boundary recorded; no adapter, lease or approval was resumed",
                Instant.ofEpochMilli(recoveredAt),
                com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus.EVIDENCE_GAP,
                "RECOVERY_SOURCE_UNLINKED");
        insertTimeline(connection, event);
        insertOutbox(connection, event);
        insertEvidence(connection, evidence);
        upsertRunStatus(connection, event);
    }

    private static String stableRecoverySuffix(StableId runId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(runId.value().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest, 0, 16);
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private record RecoveryRun(StableId runId, StableId organizationId, StableId missionId,
                               StableId resourceSpaceId, StableId policySetId,
                               String previousStatus, String effectiveStatus,
                               int invalidatedLeaseCount) {
    }

    @Override
    public List<EventEnvelope> events(StableId organizationId, StableId runId) {
        return SqliteTransaction.execute(database, connection -> {
            List<EventEnvelope> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT event_id, schema_version, event_type, sequence, event_timestamp, "
                            + "trace_id, organization_id, executor_id, agent_profile_id, "
                            + "agent_instance_id, resource_space_id, mission_id, run_id, node_id, "
                            + "policy_set_id, payload_json FROM timeline_events "
                            + "WHERE organization_id=? AND run_id=? ORDER BY sequence")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(readEvent(rows));
                    }
                }
            }
            return List.copyOf(result);
        });
    }

    static EventEnvelope readEvent(ResultSet rows) throws SQLException {
        JsonObject payload = JsonParser.parseString(rows.getString("payload_json"))
                .getAsJsonObject();
        Map<String, String> fields = new LinkedHashMap<>();
        if (payload.has("fields") && payload.get("fields").isJsonObject()) {
            payload.getAsJsonObject("fields").entrySet().forEach(entry ->
                    fields.put(entry.getKey(), entry.getValue().getAsString()));
        }
        String kind = payload.has("kind") ? payload.get("kind").getAsString() : "RUN_CONTROL";
        return new EventEnvelope(
                SchemaVersion.parse(rows.getString("schema_version")),
                new StableId(rows.getString("event_id")),
                ControlPlaneEvent.Type.fromValue(rows.getString("event_type")),
                rows.getLong("sequence"), Instant.ofEpochMilli(rows.getLong("event_timestamp")),
                rows.getString("trace_id"), new EventPayload.Data(kind, fields),
                nullableId(rows.getString("organization_id")),
                nullableId(rows.getString("executor_id")),
                nullableId(rows.getString("agent_profile_id")),
                nullableId(rows.getString("agent_instance_id")),
                nullableId(rows.getString("resource_space_id")),
                nullableId(rows.getString("mission_id")), nullableId(rows.getString("run_id")),
                nullableId(rows.getString("node_id")), nullableId(rows.getString("policy_set_id")));
    }

    private static long maxSequence(java.sql.Connection connection, StableId organizationId,
                                    StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(sequence), 0) FROM timeline_events "
                        + "WHERE organization_id=? AND run_id=?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    static void insertTimeline(java.sql.Connection connection, EventEnvelope event)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO timeline_events(
                    event_id, schema_version, event_type, sequence, event_timestamp, trace_id,
                    organization_id, executor_id, agent_profile_id, agent_instance_id,
                    resource_space_id, mission_id, run_id, node_id, policy_set_id,
                    payload_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, event.eventId().value());
            statement.setString(2, event.schemaVersion().toString());
            statement.setString(3, event.type().name());
            statement.setLong(4, event.sequence());
            statement.setLong(5, event.timestamp().toEpochMilli());
            nullable(statement, 6, event.traceId());
            nullable(statement, 7, event.organizationId());
            nullable(statement, 8, event.executorId());
            nullable(statement, 9, event.agentProfileId());
            nullable(statement, 10, event.agentInstanceId());
            nullable(statement, 11, event.resourceSpaceId());
            nullable(statement, 12, event.missionId());
            nullable(statement, 13, event.runId());
            nullable(statement, 14, event.nodeId());
            nullable(statement, 15, event.policySetId());
            statement.setString(16, payloadJson(event));
            statement.setLong(17, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        }
    }

    static void insertOutbox(java.sql.Connection connection, EventEnvelope event)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(outbox_id, event_id, channel, payload_json,
                                                 created_at, status)
                VALUES (?, ?, ?, ?, ?, 'PENDING')
                """)) {
            statement.setString(1, "outbox-" + event.eventId().value());
            statement.setString(2, event.eventId().value());
            statement.setString(3, "controlplane." + event.type().name().toLowerCase());
            statement.setString(4, payloadJson(event));
            statement.setLong(5, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        }
    }

    static void insertEvidence(java.sql.Connection connection, EvidenceRecord evidence)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO evidence_records(
                    evidence_id, organization_id, run_id, artifact_id, route_decision_id,
                    delegation_id, policy_decision_id, approval_id, action_id,
                    agent_message_id, memory_ref_id, kind, summary, created_at, status, gap_code,
                    result_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, evidence.evidenceId().value());
            statement.setString(2, evidence.organizationId().value());
            statement.setString(3, evidence.runId().value());
            nullable(statement, 4, evidence.artifactId());
            nullable(statement, 5, evidence.routeDecisionId());
            nullable(statement, 6, evidence.delegationId());
            nullable(statement, 7, evidence.policyDecisionId());
            nullable(statement, 8, evidence.approvalId());
            nullable(statement, 9, evidence.actionId());
            nullable(statement, 10, evidence.agentMessageId());
            nullable(statement, 11, evidence.memoryRefId());
            statement.setString(12, evidence.kind());
            statement.setString(13, evidence.summary());
            statement.setLong(14, evidence.createdAt().toEpochMilli());
            statement.setString(15, evidence.status().name());
            statement.setString(16, evidence.gapCode());
            nullable(statement, 17, evidence.resultId());
            statement.executeUpdate();
        }
    }

    private static void upsertRunStatus(java.sql.Connection connection, EventEnvelope event)
            throws SQLException {
        RuntimeAgentLeaseRepository.applyEventOnConnection(connection, event);
        RuntimeStateRepository.applyEventOnConnection(connection, event);
    }

    private static String statusFromLatest(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) return null;
        try {
            JsonObject payload = JsonParser.parseString(payloadJson).getAsJsonObject();
            String kind = payload.has("kind") ? payload.get("kind").getAsString() : "";
            if (!"run.pause".equals(kind) && !"run.cancel".equals(kind)
                    && !"run.progress".equals(kind) && !"run.completed".equals(kind)
                    && !"run.recovered".equals(kind)) return null;
            if (!payload.has("fields") || !payload.get("fields").isJsonObject()) return null;
            JsonObject fields = payload.getAsJsonObject("fields");
            String phase = fields.has("phase") ? fields.get("phase").getAsString() : null;
            return isKnownRunStatus(phase) ? phase : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isRestartNonTerminal(String status) {
        return "SUBMITTED".equals(status) || "RUNNING".equals(status);
    }

    /**
     * A process boundary invalidates outstanding Resume leases for both a
     * newly interrupted Run and a Run that was already PAUSED/INTERRUPTED.
     * Terminal Runs are excluded so a corrupt or stale row cannot rewrite
     * completed history during startup.
     */
    private static boolean isLeaseInvalidationCandidate(String status) {
        return "SUBMITTED".equals(status) || "RUNNING".equals(status)
                || "PAUSED".equals(status) || "INTERRUPTED".equals(status)
                || "IN_DOUBT".equals(status) || "BLOCKED".equals(status);
    }

    private static boolean isKnownRunStatus(String status) {
        if (status == null) return false;
        try {
            com.ouisani.aios.core.controlplane.domain.runtime.RunLifecycleState.valueOf(status);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }


    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        nullable(statement, index, value == null ? null : value.value());
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    private static String payloadJson(EventEnvelope event) {
        StringBuilder result = new StringBuilder("{\"kind\":\"")
                .append(escape(event.payload().kind())).append("\",\"fields\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : event.payload().fields().entrySet()) {
            if (!first) result.append(',');
            first = false;
            result.append('"').append(escape(entry.getKey())).append("\":\"")
                    .append(escape(entry.getValue())).append('"');
        }
        return result.append("}}").toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static final class JournalException extends RuntimeException {
        private final String code;

        private JournalException(String code) {
            this.code = code;
        }
    }
}
