package com.ouisani.aios.core.controlplane.application;

import com.google.gson.JsonObject;
import com.google.gson.Gson;
import com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.RunLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable Run/NodeRun state boundary.
 *
 * <p>The v32 runtime tables are the mutable source of truth for lifecycle
 * state.  The older Mission/Stage 1 status columns are updated only as a
 * compatibility projection.  Every state change in this class uses a
 * version CAS and persists its timeline event and outbox row on the same
 * SQLite connection.</p>
 */
public final class RuntimeStateRepository {

    private static final Gson JSON = new Gson();

    private final SqliteConnectionFactory database;

    public RuntimeStateRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<RunStateSnapshot> findRun(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findRunOnConnection(connection, organizationId, runId)));
    }

    public List<RunStateSnapshot> findNonTerminalRuns(StableId organizationId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        return SqliteTransaction.execute(database, connection -> {
            List<RunStateSnapshot> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT run_id, organization_id, status, version, last_event_sequence,
                           reason_code, updated_at
                      FROM runtime_run_state_facts
                     WHERE organization_id = ?
                       AND status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED', 'IN_DOUBT')
                     ORDER BY updated_at ASC, run_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readRun(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<NodeStateSnapshot> findNode(StableId organizationId, StableId runId,
                                                StableId nodeId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(nodeId, "node id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findNodeOnConnection(connection, organizationId, runId, nodeId)));
    }

    public List<NodeStateSnapshot> findNodes(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            List<NodeStateSnapshot> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT organization_id, run_id, node_id, status, version,
                           last_event_sequence, reason_code, updated_at
                      FROM runtime_node_state_facts
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY node_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readNode(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    public Optional<RunStateSnapshot> ensureRun(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(ensureRunOnConnection(connection, organizationId, runId)));
    }

    public Optional<NodeStateSnapshot> ensureNode(StableId organizationId, StableId runId,
                                                  StableId nodeId) {
        requireScope(organizationId, runId);
        Objects.requireNonNull(nodeId, "node id must not be null");
        return SqliteTransaction.execute(database, connection -> Optional.ofNullable(
                ensureNodeOnConnection(connection, organizationId, runId, nodeId)));
    }

    /** Applies one explicitly requested Run transition with CAS and a durable event. */
    public TransitionResult transitionRun(RunTransition command) {
        Objects.requireNonNull(command, "Run transition must not be null");
        try {
            validateEventScope(command.organizationId(), command.runId(), command.event());
            return SqliteTransaction.execute(database, connection ->
                    transitionRunOnConnection(connection, command));
        } catch (StateRejection failure) {
            return new TransitionResult(failure.outcome, null, failure.code);
        }
    }

    /** Applies one explicitly requested NodeRun transition with CAS and a durable event. */
    public TransitionResult transitionNode(NodeTransition command) {
        Objects.requireNonNull(command, "Node transition must not be null");
        try {
            validateEventScope(command.organizationId(), command.runId(), command.event());
            if (!command.nodeId().equals(command.event().nodeId())) {
                return new TransitionResult(Outcome.REJECTED, null, "NODE_EVENT_SCOPE_MISMATCH");
            }
            return SqliteTransaction.execute(database, connection ->
                    transitionNodeOnConnection(connection, command));
        } catch (StateRejection failure) {
            return new TransitionResult(failure.outcome, null, failure.code);
        }
    }

    /**
     * Shared journal hook.  The event has already been inserted by the caller;
     * this method advances the corresponding durable state in the same
     * transaction and mirrors it to the legacy status column.
     */
    static void applyEventOnConnection(Connection connection, EventEnvelope event)
            throws SQLException {
        Objects.requireNonNull(connection, "SQLite connection must not be null");
        Objects.requireNonNull(event, "control event must not be null");
        Optional<RunLifecycleState> runState = runStateFrom(event);
        if (event.organizationId() != null && event.runId() != null) {
            // Every Run-scoped event consumes the single Run sequence.  Events
            // such as approval, lease, result and evidence records may not
            // change the Run state, but they must still advance the durable
            // cursor or a later state event could be mistaken for a gap.
            alignRunSequenceBeforeEvent(connection, event);
            if (runState.isEmpty()) {
                advanceRunSequenceOnConnection(connection, event);
            }
        } else if (runState.isPresent()) {
            throw new StateRejection(Outcome.REJECTED, "RUN_EVENT_SCOPE_REQUIRED");
        }
        if (runState.isPresent()) {
            applyRunEventOnConnection(connection, event, runState.get());
        }
        Optional<NodeRunLifecycleState> nodeState = nodeStateFrom(event);
        if (event.nodeId() != null) {
            if (event.organizationId() == null || event.runId() == null) {
                if (nodeState.isPresent()) {
                    throw new StateRejection(Outcome.REJECTED, "NODE_EVENT_SCOPE_REQUIRED");
                }
            } else if (nodeState.isPresent()) {
                applyNodeEventOnConnection(connection, event, nodeState.get());
            } else {
                advanceNodeSequenceOnConnection(connection, event);
            }
        }
    }

    /**
     * Older application services may have written a valid Run-scoped timeline
     * event before the runtime fact hook existed.  The journal has already
     * enforced that the new event is the next global sequence, so reconcile the
     * durable cursor to the immediately preceding sequence before applying its
     * state transition.  A cursor ahead of the event remains a hard conflict.
     */
    private static void alignRunSequenceBeforeEvent(Connection connection, EventEnvelope event)
            throws SQLException {
        RunStateSnapshot current = ensureRunForEventOnConnection(connection, event);
        if (current == null) {
            throw new StateRejection(Outcome.NOT_FOUND, "RUN_NOT_FOUND");
        }
        if (current.lastEventSequence() > event.sequence()) {
            throw new StateRejection(Outcome.CONFLICT, "RUN_EVENT_SEQUENCE_CONFLICT");
        }
        if (current.lastEventSequence() >= event.sequence() - 1) return;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_run_state_facts
                   SET version = version + 1, last_event_sequence = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            long precedingSequence = event.sequence() - 1;
            statement.setLong(1, precedingSequence);
            statement.setLong(2, event.timestamp().toEpochMilli());
            statement.setString(3, current.organizationId().value());
            statement.setString(4, current.runId().value());
            statement.setLong(5, current.version());
            statement.setLong(6, precedingSequence);
            if (statement.executeUpdate() != 1) {
                throw new StateRejection(Outcome.CONFLICT, "RUN_VERSION_CONFLICT");
            }
        }
    }

    private static void advanceRunSequenceOnConnection(Connection connection, EventEnvelope event)
            throws SQLException {
        RunStateSnapshot current = ensureRunForEventOnConnection(connection, event);
        if (current == null) {
            throw new StateRejection(Outcome.NOT_FOUND, "RUN_NOT_FOUND");
        }
        if (event.sequence() <= current.lastEventSequence()) {
            if (event.sequence() == current.lastEventSequence()) return;
            throw new StateRejection(Outcome.CONFLICT, "RUN_EVENT_SEQUENCE_CONFLICT");
        }
        if (event.sequence() != current.lastEventSequence() + 1) {
            throw new StateRejection(Outcome.CONFLICT, "RUN_EVENT_SEQUENCE_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_run_state_facts
                   SET version = version + 1, last_event_sequence = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            statement.setLong(1, event.sequence());
            statement.setLong(2, event.timestamp().toEpochMilli());
            statement.setString(3, current.organizationId().value());
            statement.setString(4, current.runId().value());
            statement.setLong(5, current.version());
            statement.setLong(6, event.sequence());
            if (statement.executeUpdate() != 1) {
                throw new StateRejection(Outcome.CONFLICT, "RUN_VERSION_CONFLICT");
            }
        }
    }

    private static void advanceNodeSequenceOnConnection(Connection connection, EventEnvelope event)
            throws SQLException {
        NodeStateSnapshot current = ensureNodeForEventOnConnection(connection, event);
        if (current == null) {
            throw new StateRejection(Outcome.NOT_FOUND, "NODE_NOT_FOUND");
        }
        if (event.sequence() <= current.lastEventSequence()) {
            if (event.sequence() == current.lastEventSequence()) return;
            throw new StateRejection(Outcome.CONFLICT, "NODE_EVENT_SEQUENCE_CONFLICT");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_node_state_facts
                   SET version = version + 1, last_event_sequence = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND node_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            statement.setLong(1, event.sequence());
            statement.setLong(2, event.timestamp().toEpochMilli());
            statement.setString(3, current.organizationId().value());
            statement.setString(4, current.runId().value());
            statement.setString(5, current.nodeId().value());
            statement.setLong(6, current.version());
            statement.setLong(7, event.sequence());
            if (statement.executeUpdate() != 1) {
                throw new StateRejection(Outcome.CONFLICT, "NODE_VERSION_CONFLICT");
            }
        }
    }

    /** Creates the initial state inside the caller's Run creation transaction. */
    static void createRunStateOnConnection(Connection connection, StableId organizationId,
                                            StableId runId, RunLifecycleState state,
                                            long updatedAt, long lastEventSequence)
            throws SQLException {
        requireNonNegative(lastEventSequence, "last event sequence");
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO runtime_run_state_facts(
                    run_id, organization_id, status, version, last_event_sequence,
                    reason_code, updated_at)
                VALUES (?, ?, ?, 0, ?, NULL, ?)
                """)) {
            statement.setString(1, runId.value());
            statement.setString(2, organizationId.value());
            statement.setString(3, state.name());
            statement.setLong(4, lastEventSequence);
            statement.setLong(5, updatedAt);
            statement.executeUpdate();
        }
    }

    /** Creates one initial NodeRun state inside the caller's Run transaction. */
    static void createNodeStateOnConnection(Connection connection, StableId organizationId,
                                             StableId runId, StableId nodeId,
                                             NodeRunLifecycleState state, long updatedAt,
                                             long lastEventSequence) throws SQLException {
        requireNonNegative(lastEventSequence, "last event sequence");
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO runtime_node_state_facts(
                    organization_id, run_id, node_id, status, version,
                    last_event_sequence, reason_code, updated_at)
                VALUES (?, ?, ?, ?, 0, ?, NULL, ?)
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            statement.setString(4, state.name());
            statement.setLong(5, lastEventSequence);
            statement.setLong(6, updatedAt);
            statement.executeUpdate();
        }
    }

    private TransitionResult transitionRunOnConnection(Connection connection,
                                                        RunTransition command)
            throws SQLException {
        RunStateSnapshot current = ensureRunOnConnection(connection, command.organizationId(),
                command.runId());
        if (current == null) return result(Outcome.NOT_FOUND, "RUN_NOT_FOUND");
        StoredEvent existing = findStoredEvent(connection, command.event().eventId());
        if (existing != null) {
            if (existing.matches(command.event())
                    && current.lastEventSequence() >= command.event().sequence()
                    && current.state() == command.target()) {
                return new TransitionResult(Outcome.IDEMPOTENT, current, "EVENT_ALREADY_APPLIED");
            }
            return result(Outcome.CONFLICT, "EVENT_ID_CONFLICT");
        }
        if (current.version() != command.expectedVersion()) {
            return new TransitionResult(Outcome.CONFLICT, current, "RUN_VERSION_CONFLICT");
        }
        if (!current.state().canTransitionTo(command.target())) {
            return result(Outcome.REJECTED, "RUN_INVALID_STATE_TRANSITION");
        }
        requireNextSequence(connection, command.event());
        int updated = updateRunState(connection, current, command.target(), command.reasonCode(),
                command.event());
        if (updated != 1) return result(Outcome.CONFLICT, "RUN_VERSION_CONFLICT");
        persistEvent(connection, command.event());
        mirrorRunState(connection, command.organizationId(), command.runId(), command.target(),
                command.reasonCode(), command.event().timestamp());
        return new TransitionResult(Outcome.APPLIED,
                findRunOnConnection(connection, command.organizationId(), command.runId()), "");
    }

    private TransitionResult transitionNodeOnConnection(Connection connection,
                                                         NodeTransition command)
            throws SQLException {
        NodeStateSnapshot current = ensureNodeOnConnection(connection, command.organizationId(),
                command.runId(), command.nodeId());
        if (current == null) return result(Outcome.NOT_FOUND, "NODE_NOT_FOUND");
        StoredEvent existing = findStoredEvent(connection, command.event().eventId());
        if (existing != null) {
            if (existing.matches(command.event())
                    && current.lastEventSequence() >= command.event().sequence()
                    && current.state() == command.target()) {
                return new TransitionResult(Outcome.IDEMPOTENT, current, "EVENT_ALREADY_APPLIED");
            }
            return result(Outcome.CONFLICT, "EVENT_ID_CONFLICT");
        }
        if (current.version() != command.expectedVersion()) {
            return new TransitionResult(Outcome.CONFLICT, current, "NODE_VERSION_CONFLICT");
        }
        if (!current.state().canTransitionTo(command.target())) {
            return result(Outcome.REJECTED, "NODE_INVALID_STATE_TRANSITION");
        }
        requireNextSequence(connection, command.event());
        int updated = updateNodeState(connection, current, command.target(), command.reasonCode(),
                command.event());
        if (updated != 1) return result(Outcome.CONFLICT, "NODE_VERSION_CONFLICT");
        persistEvent(connection, command.event());
        mirrorNodeState(connection, command.organizationId(), command.runId(), command.nodeId(),
                command.target(), command.reasonCode(), command.event().timestamp());
        return new TransitionResult(Outcome.APPLIED,
                findNodeOnConnection(connection, command.organizationId(), command.runId(),
                        command.nodeId()), "");
    }

    private static void applyRunEventOnConnection(Connection connection, EventEnvelope event,
                                                   RunLifecycleState target) throws SQLException {
        RunStateSnapshot current = ensureRunForEventOnConnection(connection, event);
        if (current == null) {
            throw new StateRejection(Outcome.NOT_FOUND, "RUN_NOT_FOUND");
        }
        if (event.sequence() <= current.lastEventSequence()) {
            if (current.state() == target) return;
            throw new StateRejection(Outcome.CONFLICT, "RUN_EVENT_SEQUENCE_CONFLICT");
        }
        if (event.sequence() != current.lastEventSequence() + 1) {
            throw new StateRejection(Outcome.CONFLICT, "RUN_EVENT_SEQUENCE_CONFLICT");
        }
        if (!current.state().canTransitionTo(target)) {
            throw new StateRejection(Outcome.REJECTED, "RUN_INVALID_STATE_TRANSITION");
        }
        String reason = reasonCode(event);
        if (updateRunState(connection, current, target, reason, event) != 1) {
            throw new StateRejection(Outcome.CONFLICT, "RUN_VERSION_CONFLICT");
        }
        mirrorRunState(connection, event.organizationId(), event.runId(), target, reason,
                event.timestamp());
    }

    private static void applyNodeEventOnConnection(Connection connection, EventEnvelope event,
                                                    NodeRunLifecycleState target) throws SQLException {
        NodeStateSnapshot current = ensureNodeForEventOnConnection(connection, event);
        if (current == null) {
            throw new StateRejection(Outcome.NOT_FOUND, "NODE_NOT_FOUND");
        }
        if (event.sequence() <= current.lastEventSequence()) {
            if (current.state() == target) return;
            throw new StateRejection(Outcome.CONFLICT, "NODE_EVENT_SEQUENCE_CONFLICT");
        }
        if (!current.state().canTransitionTo(target)) {
            throw new StateRejection(Outcome.REJECTED, "NODE_INVALID_STATE_TRANSITION");
        }
        String reason = reasonCode(event);
        if (updateNodeState(connection, current, target, reason, event) != 1) {
            throw new StateRejection(Outcome.CONFLICT, "NODE_VERSION_CONFLICT");
        }
        mirrorNodeState(connection, event.organizationId(), event.runId(), event.nodeId(),
                target, reason, event.timestamp());
    }

    private static int updateRunState(Connection connection, RunStateSnapshot current,
                                      RunLifecycleState target, String reason,
                                      EventEnvelope event) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_run_state_facts
                   SET status = ?, version = version + 1, last_event_sequence = ?,
                       reason_code = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            statement.setString(1, target.name());
            statement.setLong(2, event.sequence());
            statement.setString(3, reason);
            statement.setLong(4, event.timestamp().toEpochMilli());
            statement.setString(5, current.organizationId().value());
            statement.setString(6, current.runId().value());
            statement.setLong(7, current.version());
            statement.setLong(8, event.sequence());
            return statement.executeUpdate();
        }
    }

    private static int updateNodeState(Connection connection, NodeStateSnapshot current,
                                       NodeRunLifecycleState target, String reason,
                                       EventEnvelope event) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_node_state_facts
                   SET status = ?, version = version + 1, last_event_sequence = ?,
                       reason_code = ?, updated_at = ?
                 WHERE organization_id = ? AND run_id = ? AND node_id = ? AND version = ?
                   AND last_event_sequence < ?
                """)) {
            statement.setString(1, target.name());
            statement.setLong(2, event.sequence());
            statement.setString(3, reason);
            statement.setLong(4, event.timestamp().toEpochMilli());
            statement.setString(5, current.organizationId().value());
            statement.setString(6, current.runId().value());
            statement.setString(7, current.nodeId().value());
            statement.setLong(8, current.version());
            statement.setLong(9, event.sequence());
            return statement.executeUpdate();
        }
    }

    private static RunStateSnapshot ensureRunOnConnection(Connection connection,
                                                           StableId organizationId,
                                                           StableId runId) throws SQLException {
        RunStateSnapshot current = findRunOnConnection(connection, organizationId, runId);
        if (current != null) return current;
        String baseStatus;
        long updatedAt;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT run.status AS base_status, status_row.status AS durable_status,
                       run.updated_at
                  FROM control_plane_runs run
                  LEFT JOIN control_plane_run_status status_row
                    ON status_row.run_id = run.run_id
                 WHERE run.organization_id = ? AND run.run_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                baseStatus = rows.getString("durable_status");
                if (baseStatus == null) baseStatus = rows.getString("base_status");
                updatedAt = rows.getLong("updated_at");
            }
        }
        RunLifecycleState state = parseRunState(baseStatus);
        createRunStateOnConnection(connection, organizationId, runId, state, updatedAt,
                maxSequence(connection, organizationId, runId));
        return findRunOnConnection(connection, organizationId, runId);
    }

    /**
     * The journal calls the state hook after inserting an event.  A legacy row
     * created after v32 can therefore have no runtime fact yet; seed it just
     * before this event, rather than treating the already inserted event as
     * an out-of-order transition.
     */
    private static RunStateSnapshot ensureRunForEventOnConnection(Connection connection,
                                                                   EventEnvelope event)
            throws SQLException {
        RunStateSnapshot current = findRunOnConnection(connection, event.organizationId(),
                event.runId());
        if (current != null) return current;
        current = ensureRunOnConnection(connection, event.organizationId(), event.runId());
        if (current == null || current.lastEventSequence() < event.sequence()) return current;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_run_state_facts
                   SET last_event_sequence = ?
                 WHERE organization_id = ? AND run_id = ? AND version = 0
                """)) {
            statement.setLong(1, Math.max(0, event.sequence() - 1));
            statement.setString(2, event.organizationId().value());
            statement.setString(3, event.runId().value());
            statement.executeUpdate();
        }
        return findRunOnConnection(connection, event.organizationId(), event.runId());
    }

    private static NodeStateSnapshot ensureNodeOnConnection(Connection connection,
                                                             StableId organizationId,
                                                             StableId runId,
                                                             StableId nodeId) throws SQLException {
        NodeStateSnapshot current = findNodeOnConnection(connection, organizationId, runId, nodeId);
        if (current != null) return current;
        String legacyStatus;
        long updatedAt;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT node.status, node.updated_at
                  FROM run_nodes node
                  JOIN control_plane_runs run ON run.run_id = node.run_id
                 WHERE run.organization_id = ? AND node.run_id = ? AND node.node_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                legacyStatus = rows.getString(1);
                updatedAt = rows.getLong(2);
            }
        }
        createNodeStateOnConnection(connection, organizationId, runId, nodeId,
                parseNodeState(legacyStatus), updatedAt,
                maxSequence(connection, organizationId, runId));
        return findNodeOnConnection(connection, organizationId, runId, nodeId);
    }

    private static NodeStateSnapshot ensureNodeForEventOnConnection(Connection connection,
                                                                     EventEnvelope event)
            throws SQLException {
        NodeStateSnapshot current = findNodeOnConnection(connection, event.organizationId(),
                event.runId(), event.nodeId());
        if (current != null) return current;
        current = ensureNodeOnConnection(connection, event.organizationId(), event.runId(),
                event.nodeId());
        if (current == null || current.lastEventSequence() < event.sequence()) return current;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE runtime_node_state_facts
                   SET last_event_sequence = ?
                 WHERE organization_id = ? AND run_id = ? AND node_id = ? AND version = 0
                """)) {
            statement.setLong(1, Math.max(0, event.sequence() - 1));
            statement.setString(2, event.organizationId().value());
            statement.setString(3, event.runId().value());
            statement.setString(4, event.nodeId().value());
            statement.executeUpdate();
        }
        return findNodeOnConnection(connection, event.organizationId(), event.runId(),
                event.nodeId());
    }

    private static RunStateSnapshot findRunOnConnection(Connection connection,
                                                         StableId organizationId,
                                                         StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, status, version, last_event_sequence,
                       reason_code, updated_at
                  FROM runtime_run_state_facts
                 WHERE organization_id = ? AND run_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readRun(rows) : null;
            }
        }
    }

    private static NodeStateSnapshot findNodeOnConnection(Connection connection,
                                                           StableId organizationId,
                                                           StableId runId,
                                                           StableId nodeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, node_id, status, version,
                       last_event_sequence, reason_code, updated_at
                  FROM runtime_node_state_facts
                 WHERE organization_id = ? AND run_id = ? AND node_id = ?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, nodeId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readNode(rows) : null;
            }
        }
    }

    private static RunStateSnapshot readRun(ResultSet rows) throws SQLException {
        return new RunStateSnapshot(new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                parseRunState(rows.getString("status")), rows.getLong("version"),
                rows.getLong("last_event_sequence"), rows.getString("reason_code"),
                Instant.ofEpochMilli(rows.getLong("updated_at")));
    }

    private static NodeStateSnapshot readNode(ResultSet rows) throws SQLException {
        return new NodeStateSnapshot(new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                parseNodeState(rows.getString("status")), rows.getLong("version"),
                rows.getLong("last_event_sequence"), rows.getString("reason_code"),
                Instant.ofEpochMilli(rows.getLong("updated_at")));
    }

    private static void requireNextSequence(Connection connection, EventEnvelope event)
            throws SQLException {
        long expected = maxSequence(connection, event.organizationId(), event.runId()) + 1;
        if (event.sequence() != expected) {
            throw new StateRejection(Outcome.CONFLICT, "RUN_EVENT_SEQUENCE_CONFLICT");
        }
    }

    private static long maxSequence(Connection connection, StableId organizationId,
                                    StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(sequence), 0) FROM timeline_events "
                        + "WHERE organization_id = ? AND run_id = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static void persistEvent(Connection connection, EventEnvelope event) throws SQLException {
        String payload = payloadJson(event);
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
            statement.setString(16, payload);
            statement.setLong(17, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO transactional_outbox(outbox_id, event_id, channel, payload_json,
                                                 created_at, status)
                VALUES (?, ?, ?, ?, ?, 'PENDING')
                """)) {
            statement.setString(1, "runtime-outbox-" + event.eventId().value());
            statement.setString(2, event.eventId().value());
            statement.setString(3, "controlplane." + event.type().name().toLowerCase());
            statement.setString(4, payload);
            statement.setLong(5, event.timestamp().toEpochMilli());
            statement.executeUpdate();
        }
    }

    private static void mirrorRunState(Connection connection, StableId organizationId,
                                       StableId runId, RunLifecycleState state, String reason,
                                       Instant updatedAt) throws SQLException {
        // The Stage 1 compatibility projection predates the transitional
        // runtime states.  Keep its last compatible value while PAUSING or
        // CANCELLING; the runtime facts above remain authoritative.  An
        // uncertain terminal boundary must not leave legacy readers showing a
        // successful/active execution, so expose it as BLOCKED there.
        if (state == RunLifecycleState.PAUSING || state == RunLifecycleState.CANCELLING) {
            return;
        }
        String legacy = state == RunLifecycleState.IN_DOUBT ? "BLOCKED" : state.name();
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO control_plane_run_status(run_id, status, reason_code, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(run_id) DO UPDATE SET
                    status = excluded.status,
                    reason_code = excluded.reason_code,
                    updated_at = excluded.updated_at
                """)) {
            statement.setString(1, runId.value());
            statement.setString(2, legacy);
            statement.setString(3, reason);
            statement.setLong(4, updatedAt.toEpochMilli());
            statement.executeUpdate();
        }
    }

    private static void mirrorNodeState(Connection connection, StableId organizationId,
                                        StableId runId, StableId nodeId,
                                        NodeRunLifecycleState state, String reason,
                                        Instant updatedAt) throws SQLException {
        String legacy = switch (state) {
            case PENDING, NOT_STARTED -> "PENDING";
            case RUNNING -> "RUNNING";
            // The legacy projection has no provider-waiting state.  Leaving
            // it untouched prevents a provider-open node from appearing as a
            // false ACTIVE/RUNNING node in old consumers.
            case WAITING_PROVIDER -> null;
            case SUCCEEDED -> "SUCCEEDED";
            case FAILED_SAFE_TO_RETRY, FAILED -> "FAILED";
            case CANCELLED -> "CANCELLED";
            case BLOCKED -> "BLOCKED";
            case INTERRUPTED, IN_DOUBT -> null;
        };
        if (legacy == null) return;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE run_nodes
                   SET status = ?, updated_at = ?
                 WHERE run_id = ? AND node_id = ?
                """)) {
            statement.setString(1, legacy);
            statement.setLong(2, updatedAt.toEpochMilli());
            statement.setString(3, runId.value());
            statement.setString(4, nodeId.value());
            statement.executeUpdate();
        }
    }

    private static StoredEvent findStoredEvent(Connection connection, StableId eventId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT organization_id, run_id, event_type, sequence, payload_json
                  FROM timeline_events WHERE event_id = ?
                """)) {
            statement.setString(1, eventId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return new StoredEvent(rows.getString("organization_id"),
                        rows.getString("run_id"), rows.getString("event_type"),
                        rows.getLong("sequence"), rows.getString("payload_json"));
            }
        }
    }

    private static Optional<RunLifecycleState> runStateFrom(EventEnvelope event) {
        String kind = event.payload().kind();
        if (!kind.equals("run.submitted") && !kind.equals("run.registered")
                && !kind.equals("run.completed") && !kind.equals("run.pause")
                && !kind.equals("run.cancel") && !kind.equals("run.progress")
                && !kind.equals("run.recovered")) {
            if (event.type() == ControlPlaneEvent.Type.RUN_CANCELLED) {
                return Optional.of(RunLifecycleState.CANCELLED);
            }
            return Optional.empty();
        }
        if (kind.equals("run.submitted")) return Optional.of(RunLifecycleState.SUBMITTED);
        String value = event.payload().fields().get("phase");
        if (value == null) value = event.payload().fields().get("state");
        if (value == null || value.isBlank()) return Optional.empty();
        try {
            return Optional.of(RunLifecycleState.valueOf(value));
        } catch (IllegalArgumentException ignored) {
            throw new StateRejection(Outcome.REJECTED, "RUN_STATE_UNKNOWN");
        }
    }

    private static Optional<NodeRunLifecycleState> nodeStateFrom(EventEnvelope event) {
        if (event.nodeId() == null) return Optional.empty();
        String value = event.payload().fields().get("state");
        if (value == null || value.isBlank()) return Optional.empty();
        try {
            return Optional.of(NodeRunLifecycleState.valueOf(value));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    private static String reasonCode(EventEnvelope event) {
        Map<String, String> fields = event.payload().fields();
        String value = fields.get("reasonCode");
        return value == null || value.isBlank() ? event.payload().kind() : value;
    }

    private static RunLifecycleState parseRunState(String value) {
        try {
            return RunLifecycleState.valueOf(value);
        } catch (RuntimeException failure) {
            throw new StateRejection(Outcome.REJECTED, "RUN_STATE_UNKNOWN");
        }
    }

    private static NodeRunLifecycleState parseNodeState(String value) {
        try {
            return NodeRunLifecycleState.valueOf(value);
        } catch (RuntimeException failure) {
            throw new StateRejection(Outcome.REJECTED, "NODE_STATE_UNKNOWN");
        }
    }

    private static String payloadJson(EventEnvelope event) {
        JsonObject result = new JsonObject();
        result.addProperty("kind", event.payload().kind());
        result.add("fields", JSON.toJsonTree(event.payload().fields()));
        return JSON.toJson(result);
    }

    private static void validateEventScope(StableId organizationId, StableId runId,
                                           EventEnvelope event) {
        Objects.requireNonNull(event, "transition event must not be null");
        if (!organizationId.equals(event.organizationId()) || !runId.equals(event.runId())) {
            throw new StateRejection(Outcome.REJECTED, "RUN_EVENT_SCOPE_MISMATCH");
        }
        if (event.sequence() <= 0) {
            throw new StateRejection(Outcome.REJECTED, "RUN_EVENT_SEQUENCE_INVALID");
        }
    }

    private static void requireScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
    }

    private static void requireNonNegative(long value, String field) {
        if (value < 0) throw new IllegalArgumentException(field + " must not be negative");
    }

    private static TransitionResult result(Outcome outcome, String code) {
        return new TransitionResult(outcome, null, code);
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        nullable(statement, index, value == null ? null : value.value());
    }

    public enum Outcome {
        APPLIED,
        IDEMPOTENT,
        NOT_FOUND,
        CONFLICT,
        REJECTED
    }

    public record TransitionResult(Outcome outcome, Object state, String reasonCode) {
        public TransitionResult {
            outcome = Objects.requireNonNull(outcome, "transition outcome must not be null");
            reasonCode = reasonCode == null ? "" : reasonCode;
        }

        public Optional<RunStateSnapshot> runState() {
            return state instanceof RunStateSnapshot value ? Optional.of(value) : Optional.empty();
        }

        public Optional<NodeStateSnapshot> nodeState() {
            return state instanceof NodeStateSnapshot value ? Optional.of(value) : Optional.empty();
        }
    }

    public record RunTransition(StableId organizationId, StableId runId, long expectedVersion,
                                RunLifecycleState target, String reasonCode,
                                EventEnvelope event) {
        public RunTransition {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            if (expectedVersion < 0) throw new IllegalArgumentException("expected version is invalid");
            target = Objects.requireNonNull(target);
            reasonCode = requiredText(reasonCode, "reason code");
            event = Objects.requireNonNull(event);
        }
    }

    public record NodeTransition(StableId organizationId, StableId runId, StableId nodeId,
                                 long expectedVersion, NodeRunLifecycleState target,
                                 String reasonCode, EventEnvelope event) {
        public NodeTransition {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            if (expectedVersion < 0) throw new IllegalArgumentException("expected version is invalid");
            target = Objects.requireNonNull(target);
            reasonCode = requiredText(reasonCode, "reason code");
            event = Objects.requireNonNull(event);
        }
    }

    public record RunStateSnapshot(StableId organizationId, StableId runId,
                                   RunLifecycleState state, long version,
                                   long lastEventSequence, String reasonCode,
                                   Instant updatedAt) {
        public RunStateSnapshot {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            state = Objects.requireNonNull(state);
            if (version < 0 || lastEventSequence < 0) {
                throw new IllegalArgumentException("runtime Run counters are invalid");
            }
            updatedAt = Objects.requireNonNull(updatedAt);
        }
    }

    public record NodeStateSnapshot(StableId organizationId, StableId runId, StableId nodeId,
                                    NodeRunLifecycleState state, long version,
                                    long lastEventSequence, String reasonCode,
                                    Instant updatedAt) {
        public NodeStateSnapshot {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            state = Objects.requireNonNull(state);
            if (version < 0 || lastEventSequence < 0) {
                throw new IllegalArgumentException("runtime NodeRun counters are invalid");
            }
            updatedAt = Objects.requireNonNull(updatedAt);
        }
    }

    private record StoredEvent(String organizationId, String runId, String eventType,
                               long sequence, String payloadJson) {
        private boolean matches(EventEnvelope event) {
            return Objects.equals(organizationId,
                            event.organizationId() == null ? null : event.organizationId().value())
                    && Objects.equals(runId, event.runId() == null ? null : event.runId().value())
                    && Objects.equals(eventType, event.type().name())
                    && sequence == event.sequence()
                    && Objects.equals(payloadJson, RuntimeStateRepository.payloadJson(event));
        }
    }

    private static final class StateRejection extends RuntimeException {
        private final Outcome outcome;
        private final String code;

        private StateRejection(Outcome outcome, String code) {
            super(code);
            this.outcome = Objects.requireNonNull(outcome);
            this.code = Objects.requireNonNull(code);
        }
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
