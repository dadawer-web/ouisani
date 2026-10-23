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
import java.sql.Types;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Persistence boundary for the facts produced by AdapterExecutionService.
 * Evidence references are accepted only after these facts exist in the same
 * organization/run scope; display text is never used as a lineage key.
 */
public final class AdapterExecutionEvidenceRepository {

    private final SqliteConnectionFactory database;

    public AdapterExecutionEvidenceRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /**
     * Composition seam for repositories that must share this control-plane
     * SQLite database.  It does not open a connection or expose credentials.
     */
    public SqliteConnectionFactory connectionFactory() {
        return database;
    }

    public void recordRoute(RouteFact value) {
        Objects.requireNonNull(value, "route fact must not be null");
        SqliteTransaction.execute(database, connection -> {
            ensureRunScope(connection, value.organizationId(), value.runId());
            if (exists(connection, "execution_route_facts", "route_decision_id",
                    value.organizationId(), value.runId(), value.routeDecisionId())) {
                return null;
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO execution_route_facts(
                        route_decision_id, organization_id, run_id, node_id,
                        agent_profile_id, agent_instance_id, executor_id,
                        assignment_lease_id, policy_lease_id, policy_set_id,
                        policy_version, resource_space_id, rules_version, trace_id, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.routeDecisionId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.runId().value());
                statement.setString(4, value.nodeId().value());
                statement.setString(5, value.agentProfileId().value());
                statement.setString(6, value.agentInstanceId().value());
                statement.setString(7, value.executorId().value());
                statement.setString(8, value.assignmentLeaseId().value());
                statement.setString(9, value.policyLeaseId().value());
                statement.setString(10, value.policySetId().value());
                statement.setLong(11, value.policyVersion());
                statement.setString(12, value.resourceSpaceId().value());
                statement.setString(13, value.rulesVersion());
                statement.setString(14, value.traceId());
                statement.setLong(15, value.createdAt().toEpochMilli());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("ROUTE_FACT_CONFLICT",
                        "route decision fact was not persisted", failure);
            }
            return null;
        });
    }

    public void recordAction(ActionFact value) {
        Objects.requireNonNull(value, "action fact must not be null");
        SqliteTransaction.execute(database, connection -> {
            ensureRunScope(connection, value.organizationId(), value.runId());
            if (exists(connection, "execution_action_facts", "action_id",
                    value.organizationId(), value.runId(), value.actionId())) {
                return null;
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO execution_action_facts(
                        action_id, organization_id, run_id, node_id, route_decision_id,
                        delegation_id, policy_decision_id, approval_id, agent_instance_id,
                        capability, operation, action_digest, parameter_summary, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.actionId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.runId().value());
                statement.setString(4, value.nodeId().value());
                statement.setString(5, value.routeDecisionId().value());
                statement.setString(6, value.delegationId().value());
                statement.setString(7, value.policyDecisionId().value());
                nullable(statement, 8, value.approvalId());
                statement.setString(9, value.agentInstanceId().value());
                statement.setString(10, value.capability());
                statement.setString(11, value.operation());
                statement.setString(12, value.actionDigest());
                statement.setString(13, value.parameterSummary());
                statement.setLong(14, value.createdAt().toEpochMilli());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("ACTION_FACT_CONFLICT",
                        "action fact was not persisted", failure);
            }
            return null;
        });
    }

    public void recordResult(ResultFact value) {
        Objects.requireNonNull(value, "result fact must not be null");
        SqliteTransaction.execute(database, connection -> {
            ensureRunScope(connection, value.organizationId(), value.runId());
            if (exists(connection, "execution_result_facts", "result_id",
                    value.organizationId(), value.runId(), value.resultId())) {
                return null;
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO execution_result_facts(
                        result_id, organization_id, run_id, node_id, route_decision_id,
                        delegation_id, policy_decision_id, approval_id, action_id,
                        agent_instance_id, executor_id, result_status, summary, observed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, value.resultId().value());
                statement.setString(2, value.organizationId().value());
                statement.setString(3, value.runId().value());
                statement.setString(4, value.nodeId().value());
                statement.setString(5, value.routeDecisionId().value());
                statement.setString(6, value.delegationId().value());
                statement.setString(7, value.policyDecisionId().value());
                nullable(statement, 8, value.approvalId());
                statement.setString(9, value.actionId().value());
                statement.setString(10, value.agentInstanceId().value());
                statement.setString(11, value.executorId().value());
                statement.setString(12, value.resultStatus());
                statement.setString(13, value.summary());
                statement.setLong(14, value.observedAt().toEpochMilli());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("RESULT_FACT_CONFLICT",
                        "result fact was not persisted", failure);
            }
            return null;
        });
    }

    public boolean routeExists(StableId organizationId, StableId runId, StableId routeDecisionId) {
        return existsInScope("execution_route_facts", "route_decision_id",
                organizationId, runId, routeDecisionId);
    }

    /** Reads the persisted route identity facts back in their original scope. */
    public Optional<RouteFact> findRoute(StableId organizationId, StableId runId,
                                         StableId routeDecisionId) {
        if (organizationId == null || runId == null || routeDecisionId == null) {
            return Optional.empty();
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT route_decision_id, organization_id, run_id, node_id,
                           agent_profile_id, agent_instance_id, executor_id,
                           assignment_lease_id, policy_lease_id, policy_set_id,
                           policy_version, resource_space_id, rules_version, trace_id, created_at
                      FROM execution_route_facts
                     WHERE route_decision_id = ? AND organization_id = ? AND run_id = ?
                    """)) {
                statement.setString(1, routeDecisionId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readRoute(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Returns every persisted route fact for one Run in stable order. */
    public java.util.List<RouteFact> findRoutes(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            java.util.List<RouteFact> result = new java.util.ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT route_decision_id, organization_id, run_id, node_id,
                           agent_profile_id, agent_instance_id, executor_id,
                           assignment_lease_id, policy_lease_id, policy_set_id,
                           policy_version, resource_space_id, rules_version, trace_id, created_at
                      FROM execution_route_facts
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY created_at ASC, route_decision_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readRoute(rows));
                }
            }
            return java.util.List.copyOf(result);
        });
    }

    public boolean delegationExists(StableId organizationId, StableId runId, StableId delegationId) {
        return existsInScope("delegation_leases", "delegation_id",
                organizationId, runId, delegationId);
    }

    public boolean actionExists(StableId organizationId, StableId runId, StableId actionId) {
        return existsInScope("execution_action_facts", "action_id",
                organizationId, runId, actionId);
    }

    /**
     * Reads the persisted action identity and authorization references back in
     * the requested organization/run scope.  The lookup is deliberately
     * action-id based; callers must not use a display label as lineage proof.
     */
    public Optional<ActionFact> findAction(StableId organizationId, StableId runId,
                                           StableId actionId) {
        if (organizationId == null || runId == null || actionId == null) {
            return Optional.empty();
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT action_id, organization_id, run_id, node_id, route_decision_id,
                           delegation_id, policy_decision_id, approval_id, agent_instance_id,
                           capability, operation, action_digest, parameter_summary, created_at
                      FROM execution_action_facts
                     WHERE action_id = ? AND organization_id = ? AND run_id = ?
                    """)) {
                statement.setString(1, actionId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readAction(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Returns every persisted adapter Action fact for one Run in stable order. */
    public java.util.List<ActionFact> findActions(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            java.util.List<ActionFact> result = new java.util.ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT action_id, organization_id, run_id, node_id, route_decision_id,
                           delegation_id, policy_decision_id, approval_id, agent_instance_id,
                           capability, operation, action_digest, parameter_summary, created_at
                      FROM execution_action_facts
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY created_at ASC, action_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readAction(rows));
                }
            }
            return java.util.List.copyOf(result);
        });
    }

    /**
     * Resolves one complete adapter execution lineage from its action id.
     * Missing route or result is represented as an empty lookup rather than a
     * fabricated success; scope or reference inconsistencies are rejected by
     * the immutable aggregate constructor.
     */
    public Optional<ExecutionEvidence> findExecutionEvidenceByAction(
            StableId organizationId, StableId runId, StableId actionId) {
        Optional<ActionFact> action = findAction(organizationId, runId, actionId);
        if (action.isEmpty()) return Optional.empty();
        Optional<RouteFact> route = findRoute(organizationId, runId, action.get().routeDecisionId());
        Optional<ResultFact> result = findResultByAction(organizationId, runId, actionId);
        if (route.isEmpty() || result.isEmpty()) return Optional.empty();
        return Optional.of(new ExecutionEvidence(route.get(), action.get(), result.get()));
    }

    public boolean resultExists(StableId organizationId, StableId runId, StableId resultId) {
        return existsInScope("execution_result_facts", "result_id",
                organizationId, runId, resultId);
    }

    /** Reads the terminal result lineage back, including the executor identity. */
    public Optional<ResultFact> findResult(StableId organizationId, StableId runId,
                                           StableId resultId) {
        if (organizationId == null || runId == null || resultId == null) {
            return Optional.empty();
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT result_id, organization_id, run_id, node_id, route_decision_id,
                           delegation_id, policy_decision_id, approval_id, action_id,
                           agent_instance_id, executor_id, result_status, summary, observed_at
                      FROM execution_result_facts
                     WHERE result_id = ? AND organization_id = ? AND run_id = ?
                    """)) {
                statement.setString(1, resultId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readResult(rows)) : Optional.empty();
                }
            }
        });
    }

    /** Returns every persisted adapter Result fact for one Run in stable order. */
    public java.util.List<ResultFact> findResults(StableId organizationId, StableId runId) {
        requireScope(organizationId, runId);
        return SqliteTransaction.execute(database, connection -> {
            java.util.List<ResultFact> result = new java.util.ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT result_id, organization_id, run_id, node_id, route_decision_id,
                           delegation_id, policy_decision_id, approval_id, action_id,
                           agent_instance_id, executor_id, result_status, summary, observed_at
                      FROM execution_result_facts
                     WHERE organization_id = ? AND run_id = ?
                     ORDER BY observed_at ASC, result_id ASC
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(readResult(rows));
                }
            }
            return java.util.List.copyOf(result);
        });
    }

    private Optional<ResultFact> findResultByAction(StableId organizationId, StableId runId,
                                                    StableId actionId) {
        if (organizationId == null || runId == null || actionId == null) {
            return Optional.empty();
        }
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT result_id, organization_id, run_id, node_id, route_decision_id,
                           delegation_id, policy_decision_id, approval_id, action_id,
                           agent_instance_id, executor_id, result_status, summary, observed_at
                      FROM execution_result_facts
                     WHERE action_id = ? AND organization_id = ? AND run_id = ?
                     ORDER BY observed_at DESC, result_id DESC
                     LIMIT 1
                    """)) {
                statement.setString(1, actionId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(readResult(rows)) : Optional.empty();
                }
            }
        });
    }

    private static ActionFact readAction(ResultSet rows) throws SQLException {
        return new ActionFact(
                new StableId(rows.getString("action_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                new StableId(rows.getString("route_decision_id")),
                new StableId(rows.getString("delegation_id")),
                new StableId(rows.getString("policy_decision_id")),
                nullableId(rows.getString("approval_id")),
                new StableId(rows.getString("agent_instance_id")),
                rows.getString("capability"), rows.getString("operation"),
                rows.getString("action_digest"), rows.getString("parameter_summary"),
                Instant.ofEpochMilli(rows.getLong("created_at")));
    }

    private static RouteFact readRoute(ResultSet rows) throws SQLException {
        return new RouteFact(
                new StableId(rows.getString("route_decision_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                new StableId(rows.getString("agent_profile_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("executor_id")),
                new StableId(rows.getString("assignment_lease_id")),
                new StableId(rows.getString("policy_lease_id")),
                new StableId(rows.getString("policy_set_id")),
                rows.getLong("policy_version"),
                new StableId(rows.getString("resource_space_id")),
                rows.getString("rules_version"), rows.getString("trace_id"),
                Instant.ofEpochMilli(rows.getLong("created_at")));
    }

    private static ResultFact readResult(ResultSet rows) throws SQLException {
        return new ResultFact(
                new StableId(rows.getString("result_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("node_id")),
                new StableId(rows.getString("route_decision_id")),
                new StableId(rows.getString("delegation_id")),
                new StableId(rows.getString("policy_decision_id")),
                nullableId(rows.getString("approval_id")),
                new StableId(rows.getString("action_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("executor_id")),
                rows.getString("result_status"), rows.getString("summary"),
                Instant.ofEpochMilli(rows.getLong("observed_at")));
    }

    private boolean existsInScope(String table, String column, StableId organizationId,
                                  StableId runId, StableId id) {
        if (organizationId == null || runId == null || id == null) return false;
        return SqliteTransaction.execute(database, connection ->
                exists(connection, table, column, organizationId, runId, id));
    }

    private static void requireScope(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
    }

    private static boolean exists(Connection connection, String table, String column,
                                  StableId organizationId, StableId runId, StableId id)
            throws SQLException {
        String sql = "SELECT 1 FROM " + table + " WHERE " + column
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

    private static void ensureRunScope(Connection connection, StableId organizationId,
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

    private static void nullable(PreparedStatement statement, int index, StableId value)
            throws SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value.value());
    }

    private static StableId nullableId(String value) {
        return value == null ? null : new StableId(value);
    }

    public record RouteFact(StableId routeDecisionId, StableId organizationId, StableId runId,
                            StableId nodeId, StableId agentProfileId, StableId agentInstanceId,
                            StableId executorId, StableId assignmentLeaseId,
                            StableId policyLeaseId, StableId policySetId, long policyVersion,
                            StableId resourceSpaceId, String rulesVersion, String traceId,
                            Instant createdAt) {
        public RouteFact {
            requireIds(routeDecisionId, organizationId, runId, nodeId, agentProfileId,
                    agentInstanceId, executorId, assignmentLeaseId, policyLeaseId,
                    policySetId, resourceSpaceId);
            if (policyVersion < 1) throw new IllegalArgumentException("policy version must be positive");
            rulesVersion = requireText(rulesVersion, "rulesVersion");
            traceId = requireText(traceId, "traceId");
            createdAt = Objects.requireNonNull(createdAt, "createdAt");
        }
    }

    public record ActionFact(StableId actionId, StableId organizationId, StableId runId,
                             StableId nodeId, StableId routeDecisionId, StableId delegationId,
                             StableId policyDecisionId, StableId approvalId,
                             StableId agentInstanceId, String capability, String operation,
                             String actionDigest, String parameterSummary, Instant createdAt) {
        public ActionFact {
            requireIds(actionId, organizationId, runId, nodeId, routeDecisionId,
                    delegationId, policyDecisionId, agentInstanceId);
            capability = requireText(capability, "capability");
            operation = requireText(operation, "operation");
            actionDigest = requireText(actionDigest, "actionDigest");
            parameterSummary = requireText(parameterSummary, "parameterSummary");
            if (parameterSummary.length() > 2000) throw new IllegalArgumentException(
                    "parameter summary is too long");
            createdAt = Objects.requireNonNull(createdAt, "createdAt");
        }
    }

    public record ResultFact(StableId resultId, StableId organizationId, StableId runId,
                             StableId nodeId, StableId routeDecisionId, StableId delegationId,
                             StableId policyDecisionId, StableId approvalId, StableId actionId,
                             StableId agentInstanceId, StableId executorId, String resultStatus,
                             String summary, Instant observedAt) {
        public ResultFact {
            requireIds(resultId, organizationId, runId, nodeId, routeDecisionId,
                    delegationId, policyDecisionId, actionId, agentInstanceId, executorId);
            resultStatus = requireText(resultStatus, "resultStatus");
            summary = requireText(summary, "summary");
            if (summary.length() > 2000) throw new IllegalArgumentException("summary is too long");
            observedAt = Objects.requireNonNull(observedAt, "observedAt");
        }
    }

    /** Complete, scope-checked route/action/result reverse lookup. */
    public record ExecutionEvidence(RouteFact route, ActionFact action, ResultFact result) {
        public ExecutionEvidence {
            route = Objects.requireNonNull(route, "execution route must not be null");
            action = Objects.requireNonNull(action, "execution action must not be null");
            result = Objects.requireNonNull(result, "execution result must not be null");
            if (!route.organizationId().equals(action.organizationId())
                    || !route.runId().equals(action.runId())
                    || !route.routeDecisionId().equals(action.routeDecisionId())
                    || !route.agentInstanceId().equals(action.agentInstanceId())
                    || !result.organizationId().equals(action.organizationId())
                    || !result.runId().equals(action.runId())
                    || !result.actionId().equals(action.actionId())
                    || !result.routeDecisionId().equals(action.routeDecisionId())
                    || !result.delegationId().equals(action.delegationId())
                    || !result.policyDecisionId().equals(action.policyDecisionId())
                    || !Objects.equals(result.approvalId(), action.approvalId())
                    || !result.agentInstanceId().equals(action.agentInstanceId())
                    || !result.executorId().equals(route.executorId())) {
                throw new IllegalArgumentException("execution evidence references are inconsistent");
            }
        }
    }

    private static void requireIds(StableId... values) {
        for (StableId value : values) Objects.requireNonNull(value, "execution fact id");
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return value;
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
