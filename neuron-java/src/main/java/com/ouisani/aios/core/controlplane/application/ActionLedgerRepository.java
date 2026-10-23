package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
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
import java.util.UUID;

/**
 * Durable claim/transition boundary for governed side effects.
 *
 * <p>The unique organization/run/idempotency key constraint and the insert
 * performed inside one SQLite transaction make the transition into
 * {@code EXECUTING} the claim.  A second process can observe the row, but it
 * cannot become a second owner.  Startup converts claims owned by a previous
 * process into {@code IN_DOUBT}; this is an explicit no-auto-retry boundary,
 * not a recovery implementation.</p>
 */
public final class ActionLedgerRepository {

    private static final String SELECT_COLUMNS = """
            action_id, idempotency_key, action_digest,
            organization_id, run_id, node_run_id, agent_instance_id,
            executor_id, delegation_id, policy_decision_id, approval_id,
            tool, capability, target, state, attempt,
            started_at, finished_at, result_ref, result_summary, error,
            version, owner_token
            """;

    private final SqliteConnectionFactory database;
    private final String ownerToken;

    /** Creates a process owner and closes claims left by an earlier owner. */
    public ActionLedgerRepository(SqliteConnectionFactory database) {
        this(database, true);
    }

    /**
     * Package/test composition seam.  Production startup keeps the recovery
     * boundary enabled; a same-process reader can opt out when it only wants
     * to inspect an already-owned claim.
     */
    public ActionLedgerRepository(SqliteConnectionFactory database,
                                  boolean recoverPreviousOwnerClaims) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        this.ownerToken = "ledger-owner-" + UUID.randomUUID();
        if (recoverPreviousOwnerClaims) recoverPreviousOwnerClaims();
    }

    public String ownerToken() {
        return ownerToken;
    }

    /** Atomically claims one idempotency scope before a real tool invocation. */
    public ClaimResult claim(ClaimCommand command) {
        Objects.requireNonNull(command, "action claim must not be null");
        return SqliteTransaction.execute(database, connection -> {
            long now = command.requestedAt().toEpochMilli();
            int inserted;
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT OR IGNORE INTO action_ledger(
                        action_id, idempotency_key, action_digest,
                        organization_id, run_id, node_run_id, agent_instance_id,
                        executor_id, delegation_id, policy_decision_id, approval_id,
                        tool, capability, target, state, attempt,
                        started_at, finished_at, result_ref, result_summary, error,
                        version, owner_token, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'EXECUTING', ?,
                            ?, NULL, NULL, NULL, NULL, 0, ?, ?, ?)
                    """)) {
                statement.setString(1, command.actionId());
                statement.setString(2, command.idempotencyKey());
                statement.setString(3, command.actionDigest());
                statement.setString(4, command.organizationId().value());
                statement.setString(5, command.runId().value());
                statement.setString(6, command.nodeRunId().value());
                statement.setString(7, command.agentInstanceId().value());
                nullable(statement, 8, command.executorId());
                nullable(statement, 9, command.delegationId());
                nullable(statement, 10, command.policyDecisionId());
                nullable(statement, 11, command.approvalId());
                statement.setString(12, command.tool());
                statement.setString(13, command.capability());
                statement.setString(14, command.target());
                statement.setInt(15, command.attempt());
                statement.setLong(16, now);
                statement.setString(17, ownerToken);
                statement.setLong(18, now);
                statement.setLong(19, now);
                inserted = statement.executeUpdate();
            }

            ActionRecord current = findByScopeOnConnection(connection,
                    command.organizationId(), command.runId(), command.idempotencyKey());
            if (inserted == 1 && current != null) {
                return ClaimResult.claimed(current);
            }
            if (current == null) {
                ActionRecord sameAction = findByActionOnConnection(connection, command.actionId());
                if (sameAction != null) {
                    return ClaimResult.conflict("ACTION_ID_CONFLICT", sameAction);
                }
                throw new RepositoryException("ACTION_CLAIM_NOT_VISIBLE",
                        "SQLite accepted no action claim and no existing row is visible");
            }
            if (!sameExecutionContext(current, command)) {
                return ClaimResult.conflict("ACTION_CONTEXT_CONFLICT", current);
            }
            if (!current.actionDigest().equals(command.actionDigest())) {
                return ClaimResult.conflict("ACTION_DIGEST_CONFLICT", current);
            }
            return switch (current.state()) {
                case COMPLETED, FAILED, CANCELLED -> ClaimResult.replay(current);
                case EXECUTING -> ClaimResult.inFlight(current);
                case IN_DOUBT, UNKNOWN -> ClaimResult.inDoubt(current);
            };
        });
    }

    /** Commits a known successful result using owner and version CAS. */
    public ActionRecord complete(ActionCompletion completion) {
        Objects.requireNonNull(completion, "action completion must not be null");
        return transition(completion.organizationId(), completion.runId(), completion.actionId(),
                completion.ownerToken(), completion.expectedVersion(),
                ActionLedgerState.COMPLETED, completion.finishedAt(),
                completion.resultRef(), sanitize(completion.resultSummary()), null);
    }

    /** Commits a known tool failure; a subsequent automatic retry is never performed. */
    public ActionRecord fail(ActionFailure failure) {
        Objects.requireNonNull(failure, "action failure must not be null");
        return transition(failure.organizationId(), failure.runId(), failure.actionId(),
                failure.ownerToken(), failure.expectedVersion(), ActionLedgerState.FAILED,
                failure.finishedAt(), null, null,
                sanitize(failure.error()));
    }

    /** Marks an uncertain side effect explicitly; no automatic retry is allowed. */
    public ActionRecord markInDoubt(InDoubtCommand command) {
        Objects.requireNonNull(command, "in-doubt transition must not be null");
        return transition(command.organizationId(), command.runId(), command.actionId(),
                command.ownerToken(), command.expectedVersion(), ActionLedgerState.IN_DOUBT,
                command.observedAt(), null, null, sanitize(command.reason()));
    }

    /** Cancels an owned claim before a known result is committed. */
    public ActionRecord cancel(ActionCancellation cancellation) {
        Objects.requireNonNull(cancellation, "action cancellation must not be null");
        return transition(cancellation.organizationId(), cancellation.runId(),
                cancellation.actionId(), cancellation.ownerToken(),
                cancellation.expectedVersion(), ActionLedgerState.CANCELLED,
                cancellation.cancelledAt(), null, null,
                sanitize("CANCELLED:" + cancellation.reason()));
    }

    public Optional<ActionRecord> find(StableId organizationId, StableId runId,
                                       String idempotencyKey) {
        requireScope(organizationId, runId);
        requireText(idempotencyKey, "idempotencyKey");
        return SqliteTransaction.execute(database, connection -> Optional.ofNullable(
                findByScopeOnConnection(connection, organizationId, runId, idempotencyKey)));
    }

    public Optional<ActionRecord> findByActionId(StableId organizationId, StableId runId,
                                                 String actionId) {
        requireScope(organizationId, runId);
        requireText(actionId, "actionId");
        return SqliteTransaction.execute(database, connection -> Optional.ofNullable(
                findByActionOnConnection(connection, actionId, organizationId, runId)));
    }

    public List<ActionRecord> findAll(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            List<ActionRecord> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + SELECT_COLUMNS + " FROM action_ledger "
                            + "WHERE organization_id = ? AND run_id = ? "
                            + "ORDER BY started_at, action_id")) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(read(rows));
                }
            }
            return List.copyOf(result);
        });
    }

    private ActionRecord transition(StableId organizationId, StableId runId, String actionId,
                                    String transitionOwner, long expectedVersion,
                                    ActionLedgerState nextState, Instant finishedAt,
                                    String resultRef, String resultSummary, String error) {
        requireScope(organizationId, runId);
        requireText(actionId, "actionId");
        requireText(transitionOwner, "ownerToken");
        if (expectedVersion < 0) throw new IllegalArgumentException("expectedVersion must not be negative");
        if (finishedAt == null) throw new IllegalArgumentException("transition timestamp is required");
        if (nextState == ActionLedgerState.COMPLETED) requireText(resultRef, "resultRef");
        return SqliteTransaction.execute(database, connection -> {
            int updated;
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE action_ledger
                       SET state = ?, finished_at = ?, result_ref = ?, result_summary = ?,
                           error = ?, version = version + 1, updated_at = ?
                     WHERE action_id = ? AND organization_id = ? AND run_id = ?
                       AND state = 'EXECUTING' AND owner_token = ? AND version = ?
                    """)) {
                statement.setString(1, nextState.name());
                statement.setLong(2, finishedAt.toEpochMilli());
                nullable(statement, 3, resultRef);
                nullable(statement, 4, resultSummary);
                nullable(statement, 5, error);
                statement.setLong(6, finishedAt.toEpochMilli());
                statement.setString(7, actionId);
                statement.setString(8, organizationId.value());
                statement.setString(9, runId.value());
                statement.setString(10, transitionOwner);
                statement.setLong(11, expectedVersion);
                updated = statement.executeUpdate();
            }
            ActionRecord current = findByActionOnConnection(connection, actionId, organizationId, runId);
            if (updated == 1 && current != null) return current;
            if (current == null) throw new RepositoryException("ACTION_NOT_FOUND",
                    "action is not present in the requested scope");
            if (sameTerminalResult(current, nextState, resultRef, error)) return current;
            throw new RepositoryException("ACTION_CAS_CONFLICT",
                    "action owner, version or state no longer permits this transition");
        });
    }

    private void recoverPreviousOwnerClaims() {
        long now = System.currentTimeMillis();
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE action_ledger
                       SET state = 'IN_DOUBT', finished_at = ?,
                           error = 'PROCESS_RESTART_IN_DOUBT',
                           version = version + 1, updated_at = ?
                     WHERE state = 'EXECUTING' AND owner_token <> ?
                    """)) {
                statement.setLong(1, now);
                statement.setLong(2, now);
                statement.setString(3, ownerToken);
                statement.executeUpdate();
            }
            return null;
        });
    }

    private static boolean sameExecutionContext(ActionRecord current, ClaimCommand command) {
        return current.actionId().equals(command.actionId())
                && current.organizationId().equals(command.organizationId())
                && current.runId().equals(command.runId())
                && current.nodeRunId().equals(command.nodeRunId())
                && current.agentInstanceId().equals(command.agentInstanceId())
                && Objects.equals(current.executorId(), command.executorId())
                && Objects.equals(current.delegationId(), command.delegationId())
                && Objects.equals(current.policyDecisionId(), command.policyDecisionId())
                && Objects.equals(current.approvalId(), command.approvalId())
                && current.tool().equals(command.tool())
                && current.capability().equals(command.capability())
                && current.target().equals(command.target());
    }

    private static boolean sameTerminalResult(ActionRecord current, ActionLedgerState state,
                                              String resultRef, String error) {
        if (current.state() != state) return false;
        if (state == ActionLedgerState.COMPLETED) {
            return Objects.equals(current.resultRef(), resultRef);
        }
        return Objects.equals(current.error(), error);
    }

    private static ActionRecord findByScopeOnConnection(Connection connection, StableId organizationId,
                                                        StableId runId, String idempotencyKey)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM action_ledger "
                        + "WHERE organization_id = ? AND run_id = ? AND idempotency_key = ?")) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, idempotencyKey);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static ActionRecord findByActionOnConnection(Connection connection, String actionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM action_ledger WHERE action_id = ?")) {
            statement.setString(1, actionId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static ActionRecord findByActionOnConnection(Connection connection, String actionId,
                                                          StableId organizationId, StableId runId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM action_ledger "
                        + "WHERE action_id = ? AND organization_id = ? AND run_id = ?")) {
            statement.setString(1, actionId);
            statement.setString(2, organizationId.value());
            statement.setString(3, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    private static ActionRecord read(ResultSet rows) throws SQLException {
        long finishedMillis = rows.getLong("finished_at");
        Instant finishedAt = rows.wasNull() ? null : Instant.ofEpochMilli(finishedMillis);
        return new ActionRecord(
                rows.getString("action_id"), rows.getString("idempotency_key"),
                rows.getString("action_digest"), new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")), new StableId(rows.getString("node_run_id")),
                new StableId(rows.getString("agent_instance_id")), nullableId(rows.getString("executor_id")),
                nullableId(rows.getString("delegation_id")), nullableId(rows.getString("policy_decision_id")),
                nullableId(rows.getString("approval_id")), rows.getString("tool"),
                rows.getString("capability"), rows.getString("target"),
                ActionLedgerState.valueOf(rows.getString("state")), rows.getInt("attempt"),
                Instant.ofEpochMilli(rows.getLong("started_at")), finishedAt,
                rows.getString("result_ref"), rows.getString("result_summary"),
                rows.getString("error"), rows.getLong("version"), rows.getString("owner_token"));
    }

    private static void requireScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organizationId must not be null");
        Objects.requireNonNull(runId, "runId must not be null");
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
        return result;
    }

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static void nullable(PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value);
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    /** Redacts common credential forms and caps summaries; raw tool output is never stored. */
    public static String sanitize(String value) {
        if (value == null) return null;
        String result = value.replaceAll("(?i)AIOS-SUPER-SECRET-KEY", "[REDACTED]")
                .replaceAll("(?i)(authorization|token|secret|password|api[_-]?key)\\s*[:=]\\s*[^\\s,;]+",
                        "$1=[REDACTED]")
                .trim();
        return result.length() <= 512 ? result : result.substring(0, 512) + "…";
    }

    public record ClaimCommand(
            String actionId,
            String idempotencyKey,
            String actionDigest,
            StableId organizationId,
            StableId runId,
            StableId nodeRunId,
            StableId agentInstanceId,
            StableId executorId,
            StableId delegationId,
            StableId policyDecisionId,
            StableId approvalId,
            String tool,
            String capability,
            String target,
            int attempt,
            Instant requestedAt
    ) {
        public ClaimCommand {
            actionId = requireText(actionId, "actionId");
            idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
            actionDigest = requireText(actionDigest, "actionDigest");
            requireScope(organizationId, runId);
            Objects.requireNonNull(nodeRunId, "nodeRunId must not be null");
            Objects.requireNonNull(agentInstanceId, "agentInstanceId must not be null");
            tool = requireText(tool, "tool");
            capability = requireText(capability, "capability");
            target = target == null ? "" : target.trim();
            if (attempt < 1) throw new IllegalArgumentException("attempt must be positive");
            requestedAt = Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        }
    }

    public record ActionCompletion(
            StableId organizationId, StableId runId, String actionId, String ownerToken,
            long expectedVersion, String resultRef, String resultSummary, Instant finishedAt
    ) {
        public ActionCompletion {
            requireScope(organizationId, runId);
            actionId = requireText(actionId, "actionId");
            ownerToken = requireText(ownerToken, "ownerToken");
            resultRef = requireText(resultRef, "resultRef");
            if (expectedVersion < 0) throw new IllegalArgumentException("expectedVersion must not be negative");
            finishedAt = Objects.requireNonNull(finishedAt, "finishedAt must not be null");
        }
    }

    public record ActionFailure(
            StableId organizationId, StableId runId, String actionId, String ownerToken,
            long expectedVersion, String error, Instant finishedAt
    ) {
        public ActionFailure {
            requireScope(organizationId, runId);
            actionId = requireText(actionId, "actionId");
            ownerToken = requireText(ownerToken, "ownerToken");
            error = requireText(error, "error");
            if (expectedVersion < 0) throw new IllegalArgumentException("expectedVersion must not be negative");
            finishedAt = Objects.requireNonNull(finishedAt, "finishedAt must not be null");
        }
    }

    public record InDoubtCommand(
            StableId organizationId, StableId runId, String actionId, String ownerToken,
            long expectedVersion, String reason, Instant observedAt
    ) {
        public InDoubtCommand {
            requireScope(organizationId, runId);
            actionId = requireText(actionId, "actionId");
            ownerToken = requireText(ownerToken, "ownerToken");
            reason = requireText(reason, "reason");
            if (expectedVersion < 0) throw new IllegalArgumentException("expectedVersion must not be negative");
            observedAt = Objects.requireNonNull(observedAt, "observedAt must not be null");
        }
    }

    public record ActionCancellation(
            StableId organizationId, StableId runId, String actionId, String ownerToken,
            long expectedVersion, String reason, Instant cancelledAt
    ) {
        public ActionCancellation {
            requireScope(organizationId, runId);
            actionId = requireText(actionId, "actionId");
            ownerToken = requireText(ownerToken, "ownerToken");
            reason = requireText(reason, "reason");
            if (expectedVersion < 0) throw new IllegalArgumentException("expectedVersion must not be negative");
            cancelledAt = Objects.requireNonNull(cancelledAt, "cancelledAt must not be null");
        }
    }

    public enum ClaimOutcome { CLAIMED, REPLAY, IN_FLIGHT, IN_DOUBT, CONFLICT }

    public record ClaimResult(ClaimOutcome outcome, ActionRecord record, String reasonCode) {
        public ClaimResult {
            outcome = Objects.requireNonNull(outcome, "claim outcome must not be null");
            reasonCode = requireText(reasonCode, "reasonCode");
        }

        static ClaimResult claimed(ActionRecord record) {
            return new ClaimResult(ClaimOutcome.CLAIMED, Objects.requireNonNull(record), "CLAIMED");
        }

        static ClaimResult replay(ActionRecord record) {
            return new ClaimResult(ClaimOutcome.REPLAY, Objects.requireNonNull(record), "ACTION_ALREADY_SETTLED");
        }

        static ClaimResult inFlight(ActionRecord record) {
            return new ClaimResult(ClaimOutcome.IN_FLIGHT, Objects.requireNonNull(record), "ACTION_ALREADY_EXECUTING");
        }

        static ClaimResult inDoubt(ActionRecord record) {
            return new ClaimResult(ClaimOutcome.IN_DOUBT, Objects.requireNonNull(record), "ACTION_IN_DOUBT");
        }

        static ClaimResult conflict(String reasonCode, ActionRecord record) {
            return new ClaimResult(ClaimOutcome.CONFLICT, record, reasonCode);
        }
    }

    public static final class RepositoryException extends IllegalStateException {
        public RepositoryException(String code, String message) {
            super(code + ": " + message);
        }

        public RepositoryException(String code, String message, Throwable cause) {
            super(code + ": " + message, cause);
        }
    }
}
