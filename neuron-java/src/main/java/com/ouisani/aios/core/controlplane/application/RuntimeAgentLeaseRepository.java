package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceStateFact;
import com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLease;
import com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLeaseLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable source of truth for Run-scoped AgentInstances and execution
 * leases.
 *
 * <p>The repository is deliberately event-bound: the journal inserts the
 * timeline/outbox row and calls {@link #applyEventOnConnection(Connection,
 * EventEnvelope)} on the same SQLite connection.  A callback can therefore
 * never make an old in-memory route authoritative after its durable lease has
 * expired, been revoked, or been replaced.</p>
 */
public final class RuntimeAgentLeaseRepository {

    private static final List<String> NON_TERMINAL_AGENT_STATES = List.of(
            "CREATED", "RUNNING", "FAILED_SAFE_TO_RETRY", "BLOCKED", "INTERRUPTED");
    private final SqliteConnectionFactory database;

    public RuntimeAgentLeaseRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<AgentInstanceStateFact> findAgentInstance(StableId organizationId,
                                                                StableId runId,
                                                                StableId nodeId,
                                                                StableId agentInstanceId) {
        requireScope(organizationId, runId, nodeId);
        Objects.requireNonNull(agentInstanceId, "agent instance id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findAgentOnConnection(connection, organizationId, runId,
                        nodeId, agentInstanceId)));
    }

    public List<AgentInstanceStateFact> findAgentInstances(StableId organizationId,
                                                            StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            List<AgentInstanceStateFact> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT agent_instance_id, organization_id, run_id, node_id,
                           agent_profile_id, role_id, executor_id, parent_agent_instance_id,
                           status, version, last_event_sequence, reason_code,
                           identity_gap_code, created_at, updated_at
                      FROM runtime_agent_instance_state_facts
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY created_at, agent_instance_id
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readAgent(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<ExecutionLease> findLease(StableId organizationId, StableId runId,
                                               StableId nodeId, StableId leaseId) {
        requireScope(organizationId, runId, nodeId);
        Objects.requireNonNull(leaseId, "execution lease id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findLeaseOnConnection(connection, organizationId, runId,
                        nodeId, leaseId)));
    }

    public Optional<ExecutionLease> findCurrentLease(StableId organizationId, StableId runId,
                                                      StableId nodeId) {
        requireScope(organizationId, runId, nodeId);
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findActiveLeaseOnConnection(connection, organizationId,
                        runId, nodeId)));
    }

    public List<ExecutionLease> findLeases(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            List<ExecutionLease> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT lease_id, organization_id, run_id, node_id, agent_instance_id,
                           assignment_id, policy_lease_id, status, issued_at, expires_at,
                           revoked_at, version, last_event_sequence, reason_code,
                           created_at, updated_at
                      FROM runtime_execution_lease_facts
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY issued_at, lease_id
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readLease(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    /**
     * Observes and durably closes expired leases/orphaned instances.  It never
     * starts an adapter or turns an orphan into a successful/resumable state.
     */
    public StartupObservation observeStartup(Instant observedAt) {
        Objects.requireNonNull(observedAt, "startup observation time must not be null");
        return SqliteTransaction.execute(database, connection ->
                recoverOnConnection(connection, observedAt));
    }

    /**
     * Invalidates all active leases owned by an unavailable Executor and
     * records the affected Run/Node as PAUSED/INTERRUPTED with an explicit
     * WAITING_RECOVERY reason.  No adapter is called and no lease is reused.
     */
    public OfflineImpact markExecutorUnavailable(StableId executorId,
                                                  Instant observedAt,
                                                  String healthState) {
        Objects.requireNonNull(executorId, "executor id must not be null");
        Objects.requireNonNull(observedAt, "offline observation time must not be null");
        if (observedAt.toEpochMilli() < 0) {
            throw new IllegalArgumentException("offline observation time must not be negative");
        }
        String state = healthState == null || healthState.isBlank()
                ? "OFFLINE" : healthState.trim();
        if (!state.matches("[A-Z_]{2,32}")) {
            throw new IllegalArgumentException("health state is invalid");
        }
        return SqliteTransaction.execute(database, connection ->
                markExecutorUnavailableOnConnection(connection, executorId, observedAt, state));
    }

    /**
     * Validates a callback against durable identity and lease facts.  The
     * optional policy lease identity is checked too, so a replacement route
     * cannot reuse an approval or callback from an older assignment.
     */
    public CallbackValidation validateCallback(Callback callback) {
        Objects.requireNonNull(callback, "runtime callback must not be null");
        requireScope(callback.organizationId(), callback.runId(), callback.nodeId());
        return SqliteTransaction.execute(database, connection -> {
            AgentInstanceStateFact agent = findAgentOnConnection(connection,
                    callback.organizationId(), callback.runId(), callback.nodeId(),
                    callback.agentInstanceId());
            if (agent == null) return CallbackValidation.rejected("AGENT_INSTANCE_NOT_FOUND");
            if (!agent.identityComplete()) {
                return CallbackValidation.rejected("AGENT_INSTANCE_IDENTITY_INCOMPLETE");
            }
            ExecutionLease lease = findLeaseOnConnection(connection, callback.organizationId(),
                    callback.runId(), callback.nodeId(), callback.assignmentLeaseId());
            if (lease == null) return CallbackValidation.rejected("EXECUTION_LEASE_NOT_FOUND");
            if (!lease.agentInstanceId().equals(agent.agentInstanceId())) {
                return CallbackValidation.rejected("LEASE_AGENT_INSTANCE_MISMATCH");
            }
            if (!lease.policyLeaseId().equals(callback.policyLeaseId())) {
                return CallbackValidation.rejected("POLICY_LEASE_MISMATCH");
            }
            if (!agent.state().executable()) {
                return CallbackValidation.rejected("AGENT_INSTANCE_NOT_ACTIVE");
            }
            if (!lease.validAt(callback.observedAt())) {
                return CallbackValidation.rejected(
                        callback.observedAt().compareTo(lease.expiresAt()) >= 0
                                ? "EXECUTION_LEASE_EXPIRED" : "EXECUTION_LEASE_REVOKED");
            }
            return CallbackValidation.allow();
        });
    }

    /**
     * Convenience event boundary for repository-focused callers.  Production
     * orchestration normally calls the injected RunControlJournal directly.
     */
    public RunControlJournal.AppendResult append(EventEnvelope event, EvidenceRecord evidence) {
        Objects.requireNonNull(event, "runtime event must not be null");
        Objects.requireNonNull(evidence, "runtime evidence must not be null");
        try {
            SqliteTransaction.execute(database, connection -> {
                SqliteRunControlJournal.appendOnConnection(connection, event, evidence);
                return null;
            });
            return RunControlJournal.AppendResult.acceptedResult();
        } catch (RuntimeAgentLeaseRejection failure) {
            return RunControlJournal.AppendResult.rejectedResult(failure.code());
        } catch (RuntimeException failure) {
            return RunControlJournal.AppendResult.rejectedResult("RUNTIME_FACT_WRITE_REJECTED");
        }
    }

    /** Called by SqliteRunControlJournal while its transaction is still open. */
    static void applyEventOnConnection(Connection connection, EventEnvelope event)
            throws SQLException {
        Objects.requireNonNull(connection, "SQLite connection must not be null");
        Objects.requireNonNull(event, "runtime event must not be null");
        String kind = event.payload().kind();
        switch (kind) {
            case "run.node.routed", "run.node.reassigned" -> applyRouteEvent(connection, event);
            case "run.node.started" -> applyStartedEvent(connection, event);
            case "run.node.result" -> applyResultEvent(connection, event);
            case "run.cancel" -> applyRunCancellation(connection, event);
            default -> {
                // Approval, progress, evidence and callback decision events
                // still advance the Run/Node event cursors through
                // RuntimeStateRepository, but do not mutate this fact source.
            }
        }
    }

    /** Used by the process-boundary hook before it scans non-terminal Runs. */
    static StartupObservation recoverOnConnection(Connection connection, Instant observedAt)
            throws SQLException {
        int imported = reconcileLegacyAgentRows(connection);
        int expired = expireLeasesOnConnection(connection, observedAt);
        int orphaned = orphanAgentsOnConnection(connection, observedAt);
        return new StartupObservation(imported, expired, orphaned);
    }

    private static OfflineImpact markExecutorUnavailableOnConnection(Connection connection,
                                                                       StableId executorId,
                                                                       Instant observedAt,
                                                                       String healthState)
            throws SQLException {
        List<OfflineAffectedExecution> affected = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT lease.lease_id, lease.organization_id, lease.run_id, lease.node_id,
                       lease.agent_instance_id, lease.assignment_id, lease.policy_lease_id,
                       lease.status, lease.issued_at, lease.expires_at, lease.revoked_at,
                       lease.version, lease.last_event_sequence, lease.reason_code,
                       lease.created_at, lease.updated_at, agent.status AS agent_status
                  FROM runtime_execution_lease_facts lease
                  JOIN runtime_agent_instance_state_facts agent
                    ON agent.agent_instance_id = lease.agent_instance_id
                   AND agent.organization_id = lease.organization_id
                   AND agent.run_id = lease.run_id
                   AND agent.node_id = lease.node_id
                 WHERE agent.executor_id = ?
                   AND lease.status IN ('ISSUED', 'ACTIVE')
                 ORDER BY lease.organization_id, lease.run_id, lease.node_id, lease.lease_id
                """)) {
            statement.setString(1, executorId.value());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    ExecutionLease lease = readLease(rows);
                    AgentInstanceStateFact agent = findAgentOnConnection(connection,
                            lease.organizationId(), lease.runId(), lease.nodeId(),
                            lease.agentInstanceId());
                    if (agent == null) continue;
                    long sequence = leaseSequence(connection, lease.organizationId(), lease.runId());
                    EventEnvelope event = runtimeEvent(connection, lease.organizationId(),
                            lease.runId(), lease.nodeId(), lease.agentInstanceId(), sequence,
                            "run.pause", Map.of(
                                    "phase", "PAUSED",
                                    "state", "INTERRUPTED",
                                    "reasonCode", "EXECUTOR_OFFLINE",
                                    "healthState", healthState,
                                    "recoveryState", "WAITING_RECOVERY",
                                    "leaseId", lease.leaseId().value(),
                                    "executorId", executorId.value()),
                            "executor heartbeat expired; node awaits explicit recovery decision",
                            observedAt, lease.leaseId().value() + "-" + healthState);
                    transitionLease(connection, lease, ExecutionLeaseLifecycleState.IN_DOUBT,
                            event, "EXECUTOR_OFFLINE", null);
                    if (!agent.state().terminal()
                            && agent.state().canTransitionTo(AgentInstanceLifecycleState.INTERRUPTED)) {
                        transitionAgent(connection, agent, AgentInstanceLifecycleState.INTERRUPTED,
                                event, "WAITING_RECOVERY_EXECUTOR_OFFLINE");
                    }
                    StableId evidenceRef = persistRuntimeObservation(connection, event,
                            "RUNTIME_EXECUTOR_OFFLINE",
                            "executor unavailable; old lease invalidated and node waits for recovery");
                    affected.add(new OfflineAffectedExecution(lease.organizationId(), lease.runId(),
                            lease.nodeId(), lease.agentInstanceId(), lease.leaseId(), executorId,
                            "WAITING_RECOVERY", evidenceRef));
                }
            }
        }
        return new OfflineImpact(executorId, healthState, affected);
    }

    private static void applyRouteEvent(Connection connection, EventEnvelope event)
            throws SQLException {
        requireRunNodeScope(event);
        StableId agentId = requireId(event.agentInstanceId(), "agentInstanceId");
        StableId profileId = requireId(event.agentProfileId(), "agentProfileId");
        StableId executorId = requireId(event.executorId(), "executorId");
        StableId roleId = requireFieldId(event, "roleId");
        StableId assignmentId = requireFieldId(event, "assignmentId");
        StableId leaseId = requireFieldId(event, "assignmentLeaseId");
        StableId policyLeaseId = requireFieldId(event, "policyLeaseId");
        Instant expiresAt = requireEpochInstant(event, "leaseExpiresAt");
        if (!expiresAt.isAfter(event.timestamp())) {
            throw reject("EXECUTION_LEASE_EXPIRY_INVALID");
        }
        StableId parentAgentId = optionalFieldId(event, "parentAgentInstanceId");
        validateRouteReferences(connection, event, profileId, roleId, executorId, assignmentId,
                policyLeaseId, expiresAt, parentAgentId);
        ExecutionLease active = findActiveLeaseOnConnection(connection, event.organizationId(),
                event.runId(), event.nodeId());
        if (active != null) {
            if (!"run.node.reassigned".equals(event.payload().kind())) {
                throw reject("NODE_ACTIVE_EXECUTION_LEASE_EXISTS");
            }
            revokeForReplacement(connection, active, event);
        }
        if ("run.node.reassigned".equals(event.payload().kind())) {
            // P3-06 can be invoked after P3-03 has already marked the old
            // lease IN_DOUBT.  In that case there is no active lease for the
            // branch above to revoke, but the old AgentInstance still needs
            // an explicit terminal identity state before the new one is
            // admitted.
            StableId replacedAgentId = optionalFieldId(event, "replacementOf");
            if (replacedAgentId != null && !replacedAgentId.equals(agentId)) {
                AgentInstanceStateFact replaced = findAgentOnConnection(connection,
                        event.organizationId(), event.runId(), event.nodeId(), replacedAgentId);
                if (replaced != null && !replaced.state().terminal()
                        && replaced.state().canTransitionTo(AgentInstanceLifecycleState.ORPHANED)) {
                    transitionAgent(connection, replaced, AgentInstanceLifecycleState.ORPHANED,
                            event, "REASSIGNED");
                }
                StableId replacedLeaseId = optionalFieldId(event, "replacementOfLease");
                if (replacedLeaseId != null) {
                    ExecutionLease replacedLease = findLeaseOnConnection(connection,
                            event.organizationId(), event.runId(), event.nodeId(), replacedLeaseId);
                    if (replacedLease != null
                            && (replacedLease.state() == ExecutionLeaseLifecycleState.ISSUED
                            || replacedLease.state() == ExecutionLeaseLifecycleState.ACTIVE)) {
                        transitionLease(connection, replacedLease,
                                ExecutionLeaseLifecycleState.REVOKED, event,
                                "REASSIGNED", event.timestamp());
                    }
                }
            }
        }
        if (findAgentOnConnection(connection, event.organizationId(), event.runId(),
                event.nodeId(), agentId) != null
                || findLeaseOnConnection(connection, event.organizationId(), event.runId(),
                event.nodeId(), leaseId) != null) {
            throw reject("RUNTIME_FACT_ID_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO runtime_agent_instance_state_facts(
                    agent_instance_id, organization_id, run_id, node_id,
                    agent_profile_id, role_id, executor_id, parent_agent_instance_id,
                    status, version, last_event_sequence, reason_code, identity_gap_code,
                    created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', 0, ?, NULL, NULL, ?, ?)
                """)) {
            statement.setString(1, agentId.value());
            statement.setString(2, event.organizationId().value());
            statement.setString(3, event.runId().value());
            statement.setString(4, event.nodeId().value());
            statement.setString(5, profileId.value());
            statement.setString(6, roleId.value());
            statement.setString(7, executorId.value());
            nullable(statement, 8, parentAgentId);
            statement.setLong(9, event.sequence());
            statement.setLong(10, event.timestamp().toEpochMilli());
            statement.setLong(11, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw runtimeSqlFailure("AGENT_INSTANCE_FACT_WRITE_REJECTED", failure);
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO runtime_execution_lease_facts(
                    lease_id, organization_id, run_id, node_id, agent_instance_id,
                    assignment_id, policy_lease_id, status, issued_at, expires_at,
                    revoked_at, version, last_event_sequence, reason_code,
                    created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'ISSUED', ?, ?, NULL, 0, ?, NULL, ?, ?)
                """)) {
            statement.setString(1, leaseId.value());
            statement.setString(2, event.organizationId().value());
            statement.setString(3, event.runId().value());
            statement.setString(4, event.nodeId().value());
            statement.setString(5, agentId.value());
            statement.setString(6, assignmentId.value());
            statement.setString(7, policyLeaseId.value());
            statement.setLong(8, event.timestamp().toEpochMilli());
            statement.setLong(9, expiresAt.toEpochMilli());
            statement.setLong(10, event.sequence());
            statement.setLong(11, event.timestamp().toEpochMilli());
            statement.setLong(12, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw runtimeSqlFailure("EXECUTION_LEASE_FACT_WRITE_REJECTED", failure);
        }
    }

    private static void applyStartedEvent(Connection connection, EventEnvelope event)
            throws SQLException {
        if (event.nodeId() == null || event.agentInstanceId() == null) return;
        AgentInstanceStateFact agent = findAgentOnConnection(connection, event.organizationId(),
                event.runId(), event.nodeId(), event.agentInstanceId());
        if (agent == null) return; // legacy event without the new route fact
        ExecutionLease lease = currentLeaseForAgent(connection, event.organizationId(),
                event.runId(), event.nodeId(), agent.agentInstanceId());
        if (lease == null) throw reject("EXECUTION_LEASE_FACT_MISSING");
        validateLeaseIdentity(event, lease);
        if (!lease.validAt(event.timestamp())) throw reject("EXECUTION_LEASE_EXPIRED");
        transitionAgent(connection, agent, AgentInstanceLifecycleState.RUNNING, event,
                "AGENT_INSTANCE_STARTED");
        transitionLease(connection, lease, ExecutionLeaseLifecycleState.ACTIVE, event,
                "EXECUTION_LEASE_ACTIVATED", null);
    }

    private static void applyResultEvent(Connection connection, EventEnvelope event)
            throws SQLException {
        if (event.nodeId() == null || event.agentInstanceId() == null) return;
        AgentInstanceStateFact agent = findAgentOnConnection(connection, event.organizationId(),
                event.runId(), event.nodeId(), event.agentInstanceId());
        if (agent == null) return;
        ExecutionLease lease = currentLeaseForAgent(connection, event.organizationId(),
                event.runId(), event.nodeId(), agent.agentInstanceId());
        if (lease == null) throw reject("EXECUTION_LEASE_FACT_MISSING");
        validateLeaseIdentity(event, lease);
        String value = event.payload().fields().get("state");
        AgentInstanceLifecycleState agentTarget = agentResultState(value);
        ExecutionLeaseLifecycleState leaseTarget = agentTarget == AgentInstanceLifecycleState.IN_DOUBT
                ? ExecutionLeaseLifecycleState.IN_DOUBT
                : agentTarget == AgentInstanceLifecycleState.CANCELLED
                ? ExecutionLeaseLifecycleState.REVOKED : ExecutionLeaseLifecycleState.RELEASED;
        transitionAgent(connection, agent, agentTarget, event, event.payload().fields()
                .getOrDefault("reasonCode", "AGENT_INSTANCE_RESULT"));
        transitionLease(connection, lease, leaseTarget, event,
                "EXECUTION_LEASE_CLOSED", leaseTarget == ExecutionLeaseLifecycleState.REVOKED
                        ? event.timestamp() : null);
    }

    private static void applyRunCancellation(Connection connection, EventEnvelope event)
            throws SQLException {
        String phase = event.payload().fields().get("phase");
        AgentInstanceLifecycleState agentTarget = "CANCELLED".equals(phase)
                ? AgentInstanceLifecycleState.CANCELLED : AgentInstanceLifecycleState.INTERRUPTED;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT lease_id, organization_id, run_id, node_id, agent_instance_id,
                       assignment_id, policy_lease_id, status, issued_at, expires_at,
                       revoked_at, version, last_event_sequence, reason_code,
                       created_at, updated_at
                  FROM runtime_execution_lease_facts
                 WHERE organization_id = ? AND run_id = ?
                   AND status IN ('ISSUED', 'ACTIVE')
                 ORDER BY node_id, lease_id
                """)) {
            statement.setString(1, event.organizationId().value());
            statement.setString(2, event.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                List<ExecutionLease> leases = new ArrayList<>();
                while (rows.next()) leases.add(readLease(rows));
                for (ExecutionLease lease : leases) {
                    transitionLease(connection, lease, ExecutionLeaseLifecycleState.REVOKED,
                            event, "RUN_CONTROL_REVOKED", event.timestamp());
                    AgentInstanceStateFact agent = findAgentOnConnection(connection,
                            event.organizationId(), event.runId(), lease.nodeId(),
                            lease.agentInstanceId());
                    if (agent != null && !agent.state().terminal()) {
                        transitionAgent(connection, agent, agentTarget, event,
                                "RUN_CONTROL_" + phase);
                    }
                }
            }
        }
    }

    private static void revokeForReplacement(Connection connection, ExecutionLease lease,
                                             EventEnvelope event) throws SQLException {
        transitionLease(connection, lease, ExecutionLeaseLifecycleState.REVOKED, event,
                "REASSIGNED", event.timestamp());
        AgentInstanceStateFact agent = findAgentOnConnection(connection, event.organizationId(),
                event.runId(), lease.nodeId(), lease.agentInstanceId());
        if (agent != null && !agent.state().terminal()) {
            transitionAgent(connection, agent, AgentInstanceLifecycleState.ORPHANED, event,
                    "REASSIGNED");
        }
    }

    /**
     * Checks the durable ownership chain before inserting a new execution
     * fact.  SQLite foreign keys provide existence checks; these explicit
     * predicates also prevent a globally valid ID from being reused across
     * organizations, profiles, assignments or Runs.
     */
    private static void validateRouteReferences(Connection connection, EventEnvelope event,
                                                StableId profileId, StableId roleId,
                                                StableId executorId, StableId assignmentId,
                                                StableId policyLeaseId, Instant expiresAt,
                                                StableId parentAgentId) throws SQLException {
        if (event.organizationId() == null || event.resourceSpaceId() == null
                || event.missionId() == null || event.policySetId() == null) {
            throw reject("RUNTIME_ROUTE_SCOPE_INCOMPLETE");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT run.organization_id, run.mission_id, mission.resource_space_id,
                       mission.policy_set_id
                  FROM control_plane_runs run
                  JOIN mission_specs mission ON mission.mission_id = run.mission_id
                 WHERE run.run_id = ?
                """)) {
            statement.setString(1, event.runId().value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !event.organizationId().value().equals(rows.getString("organization_id"))
                        || !event.missionId().value().equals(rows.getString("mission_id"))
                        || !event.resourceSpaceId().value().equals(rows.getString("resource_space_id"))
                        || !event.policySetId().value().equals(rows.getString("policy_set_id"))) {
                    throw reject("RUNTIME_ROUTE_RUN_SCOPE_MISMATCH");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT profile.organization_id, profile.role_id
                  FROM agent_profiles profile
                 WHERE profile.agent_profile_id = ?
                """)) {
            statement.setString(1, profileId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !event.organizationId().value().equals(rows.getString("organization_id"))
                        || !roleId.value().equals(rows.getString("role_id"))) {
                    throw reject("RUNTIME_ROUTE_PROFILE_SCOPE_MISMATCH");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, agent_profile_id, executor_id, valid_from, valid_until
                  FROM executor_assignments
                 WHERE assignment_id = ?
                """)) {
            statement.setString(1, assignmentId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !event.organizationId().value().equals(rows.getString("organization_id"))
                        || !profileId.value().equals(rows.getString("agent_profile_id"))
                        || !executorId.value().equals(rows.getString("executor_id"))) {
                    throw reject("RUNTIME_ROUTE_ASSIGNMENT_SCOPE_MISMATCH");
                }
                long validFrom = rows.getLong("valid_from");
                long validUntil = rows.getLong("valid_until");
                boolean hasValidUntil = !rows.wasNull();
                long at = event.timestamp().toEpochMilli();
                if (at < validFrom || (hasValidUntil && at >= validUntil)) {
                    throw reject("RUNTIME_ROUTE_ASSIGNMENT_NOT_ACTIVE");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, resource_space_id, policy_set_id,
                       decision, expires_at
                  FROM policy_leases
                 WHERE lease_id = ?
                """)) {
            statement.setString(1, policyLeaseId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !event.organizationId().value().equals(rows.getString("organization_id"))
                        || !event.runId().value().equals(rows.getString("run_id"))
                        || !event.resourceSpaceId().value().equals(rows.getString("resource_space_id"))
                        || !event.policySetId().value().equals(rows.getString("policy_set_id"))
                        || !"ALLOW".equals(rows.getString("decision"))) {
                    throw reject("RUNTIME_ROUTE_POLICY_LEASE_MISMATCH");
                }
                long policyExpiry = rows.getLong("expires_at");
                if (expiresAt.toEpochMilli() > policyExpiry
                        || event.timestamp().toEpochMilli() >= policyExpiry) {
                    throw reject("RUNTIME_ROUTE_POLICY_LEASE_EXPIRED");
                }
            }
        }
        if (parentAgentId != null && !agentExistsInRun(connection, event.organizationId(),
                event.runId(), parentAgentId)) {
            throw reject("RUNTIME_PARENT_AGENT_SCOPE_MISMATCH");
        }
    }

    private static boolean agentExistsInRun(Connection connection, StableId organizationId,
                                            StableId runId, StableId agentInstanceId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM runtime_agent_instance_state_facts
                 WHERE organization_id = ? AND run_id = ? AND agent_instance_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, agentInstanceId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void validateLeaseIdentity(EventEnvelope event, ExecutionLease lease) {
        StableId assignmentId = requireFieldId(event, "assignmentId");
        StableId leaseId = requireFieldId(event, "assignmentLeaseId");
        StableId policyLeaseId = requireFieldId(event, "policyLeaseId");
        if (!lease.assignmentId().equals(assignmentId) || !lease.leaseId().equals(leaseId)
                || !lease.policyLeaseId().equals(policyLeaseId)) {
            throw reject("RUNTIME_EVENT_LEASE_IDENTITY_MISMATCH");
        }
    }

    private static void transitionAgent(Connection connection, AgentInstanceStateFact current,
                                        AgentInstanceLifecycleState target, EventEnvelope event,
                                        String reason) throws SQLException {
        if (event.sequence() < current.lastEventSequence()) {
            throw reject("AGENT_INSTANCE_EVENT_OUT_OF_ORDER");
        }
        if (event.sequence() == current.lastEventSequence()) {
            if (current.state() == target) return;
            throw reject("AGENT_INSTANCE_EVENT_SEQUENCE_CONFLICT");
        }
        if (!current.state().canTransitionTo(target)) {
            throw reject("AGENT_INSTANCE_INVALID_STATE_TRANSITION");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_agent_instance_state_facts
                   SET status = ?, version = version + 1, last_event_sequence = ?,
                       reason_code = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND node_id = ?
                   AND agent_instance_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            statement.setString(1, target.name());
            statement.setLong(2, event.sequence());
            statement.setString(3, reason);
            statement.setLong(4, event.timestamp().toEpochMilli());
            statement.setString(5, current.organizationId().value());
            statement.setString(6, current.runId().value());
            statement.setString(7, current.nodeId().value());
            statement.setString(8, current.agentInstanceId().value());
            statement.setLong(9, current.version());
            statement.setLong(10, event.sequence());
            if (statement.executeUpdate() != 1) throw reject("AGENT_INSTANCE_VERSION_CONFLICT");
        }
    }

    private static void transitionLease(Connection connection, ExecutionLease current,
                                        ExecutionLeaseLifecycleState target, EventEnvelope event,
                                        String reason, Instant revokedAt) throws SQLException {
        if (event.sequence() < current.lastEventSequence()) {
            throw reject("EXECUTION_LEASE_EVENT_OUT_OF_ORDER");
        }
        if (event.sequence() == current.lastEventSequence()) {
            if (current.state() == target) return;
            throw reject("EXECUTION_LEASE_EVENT_SEQUENCE_CONFLICT");
        }
        if (!current.state().canTransitionTo(target)) {
            throw reject("EXECUTION_LEASE_INVALID_STATE_TRANSITION");
        }
        if (target == ExecutionLeaseLifecycleState.ACTIVE
                && !current.validAt(event.timestamp())) {
            throw reject("EXECUTION_LEASE_EXPIRED");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_execution_lease_facts
                   SET status = ?, revoked_at = ?, version = version + 1,
                       last_event_sequence = ?, reason_code = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND node_id = ?
                   AND lease_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            statement.setString(1, target.name());
            nullable(statement, 2, revokedAt);
            statement.setLong(3, event.sequence());
            statement.setString(4, reason);
            statement.setLong(5, event.timestamp().toEpochMilli());
            statement.setString(6, current.organizationId().value());
            statement.setString(7, current.runId().value());
            statement.setString(8, current.nodeId().value());
            statement.setString(9, current.leaseId().value());
            statement.setLong(10, current.version());
            statement.setLong(11, event.sequence());
            if (statement.executeUpdate() != 1) throw reject("EXECUTION_LEASE_VERSION_CONFLICT");
        }
    }

    private static int reconcileLegacyAgentRows(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT OR IGNORE INTO runtime_agent_instance_state_facts(
                    agent_instance_id, organization_id, run_id, node_id,
                    agent_profile_id, role_id, executor_id, parent_agent_instance_id,
                    status, version, last_event_sequence, reason_code, identity_gap_code,
                    created_at, updated_at)
                SELECT old.agent_instance_id, run.organization_id, old.run_id, old.node_id,
                       CASE WHEN profile.organization_id = run.organization_id
                            THEN old.agent_profile_id ELSE NULL END,
                       CASE WHEN profile.organization_id = run.organization_id
                            THEN profile.role_id ELSE NULL END,
                       CASE WHEN EXISTS (SELECT 1 FROM executor_registry executor
                                          WHERE executor.executor_id = old.executor_id)
                            THEN old.executor_id ELSE NULL END,
                       NULL,
                       old.status, 0,
                       COALESCE((SELECT MAX(event.sequence)
                                   FROM timeline_events event
                                  WHERE event.organization_id = run.organization_id
                                    AND event.run_id = old.run_id), 0),
                       NULL,
                       CASE WHEN old.agent_profile_id IS NULL
                                  OR profile.organization_id IS NULL
                                  OR profile.organization_id <> run.organization_id
                                  OR profile.role_id IS NULL
                                  OR old.executor_id IS NULL
                                  OR NOT EXISTS (SELECT 1 FROM executor_registry executor
                                                   WHERE executor.executor_id = old.executor_id)
                            THEN 'LEGACY_IDENTITY_INCOMPLETE' ELSE NULL END,
                       old.created_at, old.updated_at
                  FROM agent_instances old
                  JOIN control_plane_runs run ON run.run_id = old.run_id
                  LEFT JOIN agent_profiles profile
                    ON profile.agent_profile_id = old.agent_profile_id
                """)) {
            return statement.executeUpdate();
        }
    }

    private static int expireLeasesOnConnection(Connection connection, Instant observedAt)
            throws SQLException {
        List<ExecutionLease> due = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT lease_id, organization_id, run_id, node_id, agent_instance_id,
                       assignment_id, policy_lease_id, status, issued_at, expires_at,
                       revoked_at, version, last_event_sequence, reason_code,
                       created_at, updated_at
                  FROM runtime_execution_lease_facts
                 WHERE status IN ('ISSUED', 'ACTIVE') AND expires_at <= ?
                 ORDER BY expires_at, lease_id
                """)) {
            statement.setLong(1, observedAt.toEpochMilli());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) due.add(readLease(rows));
            }
        }
        for (ExecutionLease lease : due) {
            EventEnvelope event = runtimeEvent(connection, lease.organizationId(), lease.runId(),
                    lease.nodeId(), lease.agentInstanceId(), leaseSequence(connection,
                            lease.organizationId(), lease.runId()), "runtime.lease.expired",
                    Map.of("leaseId", lease.leaseId().value(), "reasonCode", "LEASE_EXPIRED"),
                    "execution lease expired; no adapter was resumed", observedAt,
                    lease.leaseId().value());
            transitionLease(connection, lease, ExecutionLeaseLifecycleState.EXPIRED, event,
                    "LEASE_EXPIRED", null);
            AgentInstanceStateFact agent = findAgentOnConnection(connection, lease.organizationId(),
                    lease.runId(), lease.nodeId(), lease.agentInstanceId());
            if (agent != null && agent.state().executable()) {
                transitionAgent(connection, agent, AgentInstanceLifecycleState.ORPHANED, event,
                        "LEASE_EXPIRED");
            }
            persistRuntimeObservation(connection, event, "RUNTIME_LEASE_EXPIRED",
                    "execution lease expired; no adapter was resumed");
        }
        return due.size();
    }

    private static int orphanAgentsOnConnection(Connection connection, Instant observedAt)
            throws SQLException {
        List<AgentInstanceStateFact> candidates = new ArrayList<>();
        // The state list is a fixed code constant, not user input.  Build the
        // literals explicitly to keep the query parameter count small.
        String states = "'CREATED', 'RUNNING', 'FAILED_SAFE_TO_RETRY', 'BLOCKED', 'INTERRUPTED'";
        String query = "SELECT agent.agent_instance_id, agent.organization_id, agent.run_id, "
                + "agent.node_id, agent.agent_profile_id, agent.role_id, agent.executor_id, "
                + "agent.parent_agent_instance_id, agent.status, agent.version, "
                + "agent.last_event_sequence, agent.reason_code, agent.identity_gap_code, "
                + "agent.created_at, agent.updated_at "
                + "FROM runtime_agent_instance_state_facts agent "
                + "WHERE agent.status IN (" + states + ") "
                + "AND NOT EXISTS (SELECT 1 FROM runtime_execution_lease_facts lease "
                + "WHERE lease.organization_id = agent.organization_id "
                + "AND lease.run_id = agent.run_id "
                + "AND lease.node_id = agent.node_id "
                + "AND lease.agent_instance_id = agent.agent_instance_id "
                + "AND lease.status IN ('ISSUED', 'ACTIVE')) "
                + "ORDER BY agent.run_id, agent.node_id, agent.agent_instance_id";
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) candidates.add(readAgent(rows));
            }
        }
        for (AgentInstanceStateFact agent : candidates) {
            EventEnvelope event = runtimeEvent(connection, agent.organizationId(), agent.runId(),
                    agent.nodeId(), agent.agentInstanceId(), leaseSequence(connection,
                            agent.organizationId(), agent.runId()), "runtime.agent.orphaned",
                    Map.of("agentInstanceId", agent.agentInstanceId().value(),
                            "reasonCode", "ORPHANED_AGENT_INSTANCE"),
                    "agent instance has no active execution lease; no adapter was resumed",
                    observedAt, null);
            transitionAgent(connection, agent, AgentInstanceLifecycleState.ORPHANED, event,
                    "ORPHANED_AGENT_INSTANCE");
            persistRuntimeObservation(connection, event, "RUNTIME_AGENT_ORPHANED",
                    "agent instance has no active execution lease; no adapter was resumed");
        }
        return candidates.size();
    }

    private static StableId persistRuntimeObservation(Connection connection, EventEnvelope event,
                                                       String kind, String summary) throws SQLException {
        SqliteRunControlJournal.insertTimeline(connection, event);
        SqliteRunControlJournal.insertOutbox(connection, event);
        StableId evidenceId = observationId("evidence", event);
        EvidenceRecord evidence = new EvidenceRecord(
                evidenceId, event.organizationId(), event.runId(),
                null, null, null, null, null, null, null, null, kind, summary,
                event.timestamp(), EvidenceStatus.EVIDENCE_GAP, "RUNTIME_RESTART_BOUNDARY");
        SqliteRunControlJournal.insertEvidence(connection, evidence);
        RuntimeStateRepository.applyEventOnConnection(connection, event);
        return evidenceId;
    }

    private static EventEnvelope runtimeEvent(Connection connection, StableId organizationId,
                                              StableId runId, StableId nodeId,
                                              StableId agentInstanceId, long sequence,
                                               String kind, Map<String, String> fields,
                                               String summary, Instant observedAt,
                                               String discriminator) throws SQLException {
        RuntimeScope scope = runtimeScope(connection, organizationId, runId);
        return new EventEnvelope(
                com.ouisani.aios.core.controlplane.domain.common.SchemaVersion.V1_0,
                observationId("event", new StableId(runId.value() + "-" + kind + "-"
                        + (agentInstanceId == null ? "run" : agentInstanceId.value()) + "-"
                        + (discriminator == null ? "none" : discriminator))),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, observedAt,
                "runtime-observation", new EventPayload.Data(kind, fields), organizationId,
                null, null, agentInstanceId, scope.resourceSpaceId(), scope.missionId(), runId,
                nodeId, scope.policySetId());
    }

    private static RuntimeScope runtimeScope(Connection connection, StableId organizationId,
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
                if (!rows.next()) throw new SQLException("RUNTIME_SCOPE_NOT_FOUND");
                return new RuntimeScope(new StableId(rows.getString("resource_space_id")),
                        new StableId(rows.getString("mission_id")),
                        new StableId(rows.getString("policy_set_id")));
            }
        }
    }

    private static long leaseSequence(Connection connection, StableId organizationId,
                                      StableId runId) throws SQLException {
        return SqliteRunControlJournal.nextSequenceOnConnection(connection, organizationId, runId);
    }

    private static AgentInstanceLifecycleState agentResultState(String value) {
        if (value == null || value.isBlank()) throw reject("AGENT_INSTANCE_RESULT_STATE_MISSING");
        try {
            return AgentInstanceLifecycleState.valueOf(value);
        } catch (IllegalArgumentException failure) {
            throw reject("AGENT_INSTANCE_RESULT_STATE_INVALID");
        }
    }

    private static AgentInstanceStateFact findAgentOnConnection(Connection connection,
                                                                  StableId organizationId,
                                                                  StableId runId,
                                                                  StableId nodeId,
                                                                  StableId agentInstanceId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT agent_instance_id, organization_id, run_id, node_id,
                       agent_profile_id, role_id, executor_id, parent_agent_instance_id,
                       status, version, last_event_sequence, reason_code,
                       identity_gap_code, created_at, updated_at
                  FROM runtime_agent_instance_state_facts
                 WHERE organization_id = ? AND run_id = ? AND node_id = ?
                   AND agent_instance_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            statement.setString(4, agentInstanceId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readAgent(rows) : null;
            }
        }
    }

    private static ExecutionLease findLeaseOnConnection(Connection connection,
                                                         StableId organizationId,
                                                         StableId runId, StableId nodeId,
                                                         StableId leaseId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(leaseSelect()
                + " WHERE organization_id = ? AND run_id = ? AND node_id = ? AND lease_id = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            statement.setString(4, leaseId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readLease(rows) : null;
            }
        }
    }

    private static ExecutionLease findActiveLeaseOnConnection(Connection connection,
                                                               StableId organizationId,
                                                               StableId runId, StableId nodeId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(leaseSelect()
                + " WHERE organization_id = ? AND run_id = ? AND node_id = ?"
                + " AND status IN ('ISSUED', 'ACTIVE') ORDER BY issued_at DESC, lease_id DESC")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readLease(rows) : null;
            }
        }
    }

    private static ExecutionLease currentLeaseForAgent(Connection connection,
                                                        StableId organizationId,
                                                        StableId runId, StableId nodeId,
                                                        StableId agentInstanceId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(leaseSelect()
                + " WHERE organization_id = ? AND run_id = ? AND node_id = ?"
                + " AND agent_instance_id = ? ORDER BY issued_at DESC, lease_id DESC")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            statement.setString(4, agentInstanceId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readLease(rows) : null;
            }
        }
    }

    private static String leaseSelect() {
        return """
                SELECT lease_id, organization_id, run_id, node_id, agent_instance_id,
                       assignment_id, policy_lease_id, status, issued_at, expires_at,
                       revoked_at, version, last_event_sequence, reason_code,
                       created_at, updated_at
                  FROM runtime_execution_lease_facts
                """;
    }

    private static AgentInstanceStateFact readAgent(ResultSet rows) throws SQLException {
        return new AgentInstanceStateFact(
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                nullableId(rows.getString("agent_profile_id")),
                nullableId(rows.getString("role_id")),
                nullableId(rows.getString("executor_id")),
                nullableId(rows.getString("parent_agent_instance_id")),
                AgentInstanceLifecycleState.valueOf(rows.getString("status")),
                rows.getLong("version"), rows.getLong("last_event_sequence"),
                rows.getString("reason_code"), rows.getString("identity_gap_code"),
                Instant.ofEpochMilli(rows.getLong("created_at")),
                Instant.ofEpochMilli(rows.getLong("updated_at")));
    }

    private static ExecutionLease readLease(ResultSet rows) throws SQLException {
        return new ExecutionLease(
                new StableId(rows.getString("lease_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("assignment_id")),
                new StableId(rows.getString("policy_lease_id")),
                ExecutionLeaseLifecycleState.valueOf(rows.getString("status")),
                Instant.ofEpochMilli(rows.getLong("issued_at")),
                Instant.ofEpochMilli(rows.getLong("expires_at")),
                nullableInstant(rows.getLong("revoked_at"), rows.wasNull()),
                rows.getLong("version"), rows.getLong("last_event_sequence"),
                rows.getString("reason_code"),
                Instant.ofEpochMilli(rows.getLong("created_at")),
                Instant.ofEpochMilli(rows.getLong("updated_at")));
    }

    private static StableId requireFieldId(EventEnvelope event, String name) {
        String value = event.payload().fields().get(name);
        if (value == null || value.isBlank()) throw reject("RUNTIME_" + name.toUpperCase() + "_MISSING");
        try {
            return new StableId(value);
        } catch (IllegalArgumentException failure) {
            throw reject("RUNTIME_" + name.toUpperCase() + "_INVALID");
        }
    }

    private static StableId optionalFieldId(EventEnvelope event, String name) {
        String value = event.payload().fields().get(name);
        if (value == null || value.isBlank()) return null;
        try {
            return new StableId(value);
        } catch (IllegalArgumentException failure) {
            throw reject("RUNTIME_" + name.toUpperCase() + "_INVALID");
        }
    }

    private static Instant requireEpochInstant(EventEnvelope event, String name) {
        String value = event.payload().fields().get(name);
        if (value == null || value.isBlank()) throw reject("RUNTIME_" + name.toUpperCase() + "_MISSING");
        try {
            return Instant.ofEpochMilli(Long.parseLong(value));
        } catch (RuntimeException failure) {
            throw reject("RUNTIME_" + name.toUpperCase() + "_INVALID");
        }
    }

    private static StableId requireId(StableId value, String name) {
        if (value == null) throw reject("RUNTIME_" + name.toUpperCase() + "_MISSING");
        return value;
    }

    private static void requireRunNodeScope(EventEnvelope event) {
        if (event.organizationId() == null || event.runId() == null || event.nodeId() == null) {
            throw reject("RUNTIME_SCOPE_REQUIRED");
        }
    }

    private static void requireScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
    }

    private static void requireScope(StableId organizationId, StableId runId, StableId nodeId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(nodeId, "node id must not be null");
    }

    private static RuntimeAgentLeaseRejection reject(String code) {
        return new RuntimeAgentLeaseRejection(code);
    }

    private static SQLException runtimeSqlFailure(String code, SQLException cause) {
        SQLException failure = new SQLException(code);
        failure.initCause(cause);
        return failure;
    }

    private static StableId observationId(String prefix, EventEnvelope event) {
        return new StableId(prefix + "-" + digest(event.eventId().value()));
    }

    private static StableId observationId(String prefix, StableId value) {
        return new StableId(prefix + "-" + digest(value.value()));
    }

    private record RuntimeScope(StableId resourceSpaceId, StableId missionId,
                                StableId policySetId) {
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(bytes, 0, 16);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is required for runtime observation IDs", failure);
        }
    }

    private static StableId nullableId(String value) {
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private static Instant nullableInstant(long value, boolean wasNull) {
        return wasNull ? null : Instant.ofEpochMilli(value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void nullable(PreparedStatement statement, int index, Instant value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.INTEGER);
        else statement.setLong(index, value.toEpochMilli());
    }

    public record Callback(StableId organizationId, StableId runId, StableId nodeId,
                           StableId agentInstanceId, StableId assignmentLeaseId,
                           StableId policyLeaseId, Instant observedAt) {
        public Callback {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            policyLeaseId = Objects.requireNonNull(policyLeaseId);
            observedAt = Objects.requireNonNull(observedAt);
        }
    }

    public record CallbackValidation(boolean accepted, String reasonCode) {
        public CallbackValidation {
            reasonCode = Objects.requireNonNull(reasonCode);
        }

        static CallbackValidation allow() {
            return new CallbackValidation(true, "CALLBACK_ACCEPTED");
        }

        static CallbackValidation rejected(String reasonCode) {
            return new CallbackValidation(false, reasonCode);
        }
    }

    public record StartupObservation(int legacyAgentsImported, int expiredLeases,
                                     int orphanedAgents) {
        public StartupObservation {
            if (legacyAgentsImported < 0 || expiredLeases < 0 || orphanedAgents < 0) {
                throw new IllegalArgumentException("startup observation counts must not be negative");
            }
        }
    }

    static final class RuntimeAgentLeaseRejection extends RuntimeException {
        private RuntimeAgentLeaseRejection(String code) {
            super(code);
        }

        String code() {
            return getMessage();
        }
    }

    public record OfflineAffectedExecution(
            StableId organizationId,
            StableId runId,
            StableId nodeId,
            StableId agentInstanceId,
            StableId leaseId,
            StableId executorId,
            String recoveryState,
            StableId evidenceRef
    ) {
        /** Compatibility constructor for callers that only need impact identity. */
        public OfflineAffectedExecution(StableId organizationId, StableId runId, StableId nodeId,
                                        StableId agentInstanceId, StableId leaseId,
                                        StableId executorId, String recoveryState) {
            this(organizationId, runId, nodeId, agentInstanceId, leaseId, executorId,
                    recoveryState, null);
        }

        public OfflineAffectedExecution {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            leaseId = Objects.requireNonNull(leaseId);
            executorId = Objects.requireNonNull(executorId);
            recoveryState = Objects.requireNonNull(recoveryState);
        }
    }

    public record OfflineImpact(StableId executorId, String healthState,
                                List<OfflineAffectedExecution> affected) {
        public OfflineImpact {
            executorId = Objects.requireNonNull(executorId);
            healthState = Objects.requireNonNull(healthState);
            affected = List.copyOf(affected == null ? List.of() : affected);
        }

        public int affectedCount() {
            return affected.size();
        }
    }
}
