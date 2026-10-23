package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.health.ExecutorHealthFact;
import com.ouisani.aios.core.controlplane.domain.health.ExecutorHealthState;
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

/** Durable CAS boundary for monotonic Executor heartbeat facts. */
public final class ExecutorHealthRepository {

    private final SqliteConnectionFactory database;

    public ExecutorHealthRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public Optional<ExecutorHealthFact> find(StableId executorId) {
        Objects.requireNonNull(executorId, "executor id must not be null");
        return SqliteTransaction.execute(database, connection ->
                Optional.ofNullable(findOnConnection(connection, executorId)));
    }

    public List<ExecutorHealthFact> findAll() {
        return SqliteTransaction.execute(database, connection -> {
            List<ExecutorHealthFact> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT executor_id, health_state, last_observed_monotonic,
                           last_heartbeat_wall_clock, clock_domain_id, reason_code,
                           state_changed_at, version, updated_at
                      FROM executor_health_facts
                     ORDER BY executor_id
                    """);
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(read(rows));
            }
            return List.copyOf(result);
        });
    }

    /** Inserts or accepts one heartbeat, rejecting stale observations by domain and tick. */
    public HeartbeatResult recordHeartbeat(HeartbeatObservation observation) {
        Objects.requireNonNull(observation, "heartbeat observation must not be null");
        return SqliteTransaction.execute(database, connection ->
                recordHeartbeatOnConnection(connection, observation));
    }

    /** Applies one monitor-derived state transition with an optimistic version check. */
    public TransitionResult transition(TransitionCommand command) {
        Objects.requireNonNull(command, "health transition must not be null");
        return SqliteTransaction.execute(database, connection ->
                transitionOnConnection(connection, command));
    }

    private static HeartbeatResult recordHeartbeatOnConnection(Connection connection,
                                                                  HeartbeatObservation observation)
            throws SQLException {
        if (!executorExists(connection, observation.executorId())) {
            return new HeartbeatResult(Outcome.NOT_FOUND, null, null, "EXECUTOR_NOT_FOUND");
        }
        ExecutorHealthFact current = findOnConnection(connection, observation.executorId());
        if (current == null) {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO executor_health_facts(
                        executor_id, health_state, last_observed_monotonic,
                        last_heartbeat_wall_clock, clock_domain_id, reason_code,
                        state_changed_at, version, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                bindHeartbeat(statement, observation, observation.observedAt(), 1);
                statement.executeUpdate();
            }
            return new HeartbeatResult(Outcome.CREATED,
                    findOnConnection(connection, observation.executorId()), null, "");
        }

        // A monotonic tick is comparable only within its clock domain.  A new
        // process/domain is accepted as a fresh baseline; startup evaluation
        // uses the persisted wall clock until such a heartbeat arrives.
        if (current.clockDomainId().equals(observation.clockDomainId())
                && observation.observedMonotonic() <= current.lastObservedMonotonic()) {
            return new HeartbeatResult(Outcome.STALE, current, current.state(),
                    "HEARTBEAT_OUT_OF_ORDER");
        }
        if (current.state() != observation.state()
                && !current.state().canTransitionTo(observation.state())) {
            return new HeartbeatResult(Outcome.REJECTED, current, current.state(),
                    "HEALTH_STATE_TRANSITION_REJECTED");
        }
        Instant heartbeatAt = observation.observedAt().isAfter(current.lastHeartbeatAt())
                ? observation.observedAt() : current.lastHeartbeatAt();
        Instant stateChangedAt = current.state() == observation.state()
                ? current.stateChangedAt() : observation.observedAt();
        String reason = observation.reasonCode() == null
                ? current.reasonCode() : observation.reasonCode();
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE executor_health_facts
                   SET health_state = ?, last_observed_monotonic = ?,
                       last_heartbeat_wall_clock = ?, clock_domain_id = ?, reason_code = ?,
                       state_changed_at = ?, version = version + 1, updated_at = ?
                 WHERE executor_id = ? AND version = ?
                """)) {
            statement.setString(1, observation.state().name());
            statement.setLong(2, observation.observedMonotonic());
            statement.setLong(3, heartbeatAt.toEpochMilli());
            statement.setString(4, observation.clockDomainId());
            nullable(statement, 5, reason);
            statement.setLong(6, stateChangedAt.toEpochMilli());
            statement.setLong(7, observation.observedAt().toEpochMilli());
            statement.setString(8, observation.executorId().value());
            statement.setLong(9, current.version());
            if (statement.executeUpdate() != 1) {
                return new HeartbeatResult(Outcome.CONFLICT, findOnConnection(connection,
                        observation.executorId()), current.state(), "HEALTH_VERSION_CONFLICT");
            }
        }
        return new HeartbeatResult(Outcome.UPDATED,
                findOnConnection(connection, observation.executorId()), current.state(), "");
    }

    private static TransitionResult transitionOnConnection(Connection connection,
                                                            TransitionCommand command)
            throws SQLException {
        ExecutorHealthFact current = findOnConnection(connection, command.executorId());
        if (current == null) {
            return new TransitionResult(Outcome.NOT_FOUND, null, null, "EXECUTOR_HEALTH_NOT_FOUND");
        }
        if (current.version() != command.expectedVersion()) {
            return new TransitionResult(Outcome.CONFLICT, current, current.state(),
                    "HEALTH_VERSION_CONFLICT");
        }
        if (current.state() == command.targetState()) {
            return new TransitionResult(Outcome.IDEMPOTENT, current, current.state(), "");
        }
        if (!current.state().canTransitionTo(command.targetState())) {
            return new TransitionResult(Outcome.REJECTED, current, current.state(),
                    "HEALTH_STATE_TRANSITION_REJECTED");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE executor_health_facts
                   SET health_state = ?, reason_code = ?, state_changed_at = ?,
                       version = version + 1, updated_at = ?
                 WHERE executor_id = ? AND version = ?
                """)) {
            statement.setString(1, command.targetState().name());
            nullable(statement, 2, command.reasonCode());
            statement.setLong(3, command.observedAt().toEpochMilli());
            statement.setLong(4, command.observedAt().toEpochMilli());
            statement.setString(5, command.executorId().value());
            statement.setLong(6, command.expectedVersion());
            if (statement.executeUpdate() != 1) {
                return new TransitionResult(Outcome.CONFLICT, findOnConnection(connection,
                        command.executorId()), current.state(), "HEALTH_VERSION_CONFLICT");
            }
        }
        return new TransitionResult(Outcome.UPDATED,
                findOnConnection(connection, command.executorId()), current.state(), "");
    }

    private static boolean executorExists(Connection connection, StableId executorId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM executor_registry WHERE executor_id = ?")) {
            statement.setString(1, executorId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static ExecutorHealthFact findOnConnection(Connection connection, StableId executorId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT executor_id, health_state, last_observed_monotonic,
                       last_heartbeat_wall_clock, clock_domain_id, reason_code,
                       state_changed_at, version, updated_at
                  FROM executor_health_facts
                 WHERE executor_id = ?
                """)) {
            statement.setString(1, executorId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static ExecutorHealthFact read(ResultSet rows) throws SQLException {
        return new ExecutorHealthFact(
                new StableId(rows.getString("executor_id")),
                ExecutorHealthState.valueOf(rows.getString("health_state")),
                rows.getLong("last_observed_monotonic"),
                Instant.ofEpochMilli(rows.getLong("last_heartbeat_wall_clock")),
                rows.getString("clock_domain_id"),
                rows.getString("reason_code"),
                Instant.ofEpochMilli(rows.getLong("state_changed_at")),
                rows.getLong("version"),
                Instant.ofEpochMilli(rows.getLong("updated_at")));
    }

    private static void bindHeartbeat(PreparedStatement statement,
                                      HeartbeatObservation observation,
                                      Instant stateChangedAt,
                                      long version) throws SQLException {
        statement.setString(1, observation.executorId().value());
        statement.setString(2, observation.state().name());
        statement.setLong(3, observation.observedMonotonic());
        statement.setLong(4, observation.observedAt().toEpochMilli());
        statement.setString(5, observation.clockDomainId());
        nullable(statement, 6, observation.reasonCode());
        statement.setLong(7, stateChangedAt.toEpochMilli());
        statement.setLong(8, version - 1);
        statement.setLong(9, observation.observedAt().toEpochMilli());
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.VARCHAR);
        else statement.setString(index, value);
    }

    public enum Outcome {
        CREATED,
        UPDATED,
        IDEMPOTENT,
        STALE,
        NOT_FOUND,
        CONFLICT,
        REJECTED
    }

    public record HeartbeatObservation(
            StableId executorId,
            long observedMonotonic,
            Instant observedAt,
            String clockDomainId,
            ExecutorHealthState state,
            String reasonCode
    ) {
        public HeartbeatObservation {
            executorId = Objects.requireNonNull(executorId, "executor id must not be null");
            observedAt = Objects.requireNonNull(observedAt, "heartbeat wall time must not be null");
            if (observedAt.toEpochMilli() < 0) {
                throw new IllegalArgumentException("heartbeat wall time must not be negative");
            }
            clockDomainId = required(clockDomainId, "clock domain id");
            state = Objects.requireNonNull(state, "health state must not be null");
            reasonCode = normalizeReason(reasonCode);
        }
    }

    public record TransitionCommand(
            StableId executorId,
            ExecutorHealthState targetState,
            long expectedVersion,
            Instant observedAt,
            String reasonCode
    ) {
        public TransitionCommand {
            executorId = Objects.requireNonNull(executorId, "executor id must not be null");
            targetState = Objects.requireNonNull(targetState, "target health state must not be null");
            if (expectedVersion < 0) throw new IllegalArgumentException("expected version must not be negative");
            observedAt = Objects.requireNonNull(observedAt, "transition wall time must not be null");
            if (observedAt.toEpochMilli() < 0) {
                throw new IllegalArgumentException("transition wall time must not be negative");
            }
            reasonCode = normalizeReason(reasonCode);
        }
    }

    public record HeartbeatResult(Outcome outcome, ExecutorHealthFact fact,
                                  ExecutorHealthState previousState, String reasonCode) {
        public HeartbeatResult {
            outcome = Objects.requireNonNull(outcome, "heartbeat outcome must not be null");
            reasonCode = reasonCode == null ? "" : reasonCode;
        }
    }

    public record TransitionResult(Outcome outcome, ExecutorHealthFact fact,
                                   ExecutorHealthState previousState, String reasonCode) {
        public TransitionResult {
            outcome = Objects.requireNonNull(outcome, "transition outcome must not be null");
            reasonCode = reasonCode == null ? "" : reasonCode;
        }
    }

    private static String required(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank() || !result.equals(value) || result.length() > 128) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    private static String normalizeReason(String value) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (!result.equals(value) || !result.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
            throw new IllegalArgumentException("health reason code is invalid");
        }
        return result;
    }
}
