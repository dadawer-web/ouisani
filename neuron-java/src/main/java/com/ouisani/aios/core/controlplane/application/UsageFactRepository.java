package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable boundary for provider-reported usage and run budget snapshots.
 *
 * <p>Unknown usage is represented by absence of a fact.  This repository
 * never estimates cost from elapsed time, action count, or adapter brand.</p>
 */
public final class UsageFactRepository {

    private final SqliteConnectionFactory database;

    public UsageFactRepository(SqliteConnectionFactory database) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    /** Records one terminal result's usage idempotently. */
    public void recordUsage(UsageFact fact) {
        Objects.requireNonNull(fact, "usage fact must not be null");
        SqliteTransaction.execute(database, connection -> {
            ensureRunScope(connection, fact.organizationId(), fact.runId());
            if (existsUsage(connection, fact.organizationId(), fact.runId(), fact.resultId())) {
                return null;
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO control_plane_usage_facts(
                        usage_fact_id, organization_id, run_id, action_id, result_id,
                        agent_instance_id, executor_id, input_tokens, output_tokens,
                        cost, currency, observed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, fact.usageFactId().value());
                statement.setString(2, fact.organizationId().value());
                statement.setString(3, fact.runId().value());
                statement.setString(4, fact.actionId().value());
                statement.setString(5, fact.resultId().value());
                statement.setString(6, fact.agentInstanceId().value());
                statement.setString(7, fact.executorId().value());
                statement.setLong(8, fact.inputTokens());
                statement.setLong(9, fact.outputTokens());
                if (fact.cost() == null) statement.setNull(10, java.sql.Types.VARCHAR);
                else statement.setString(10, fact.cost().toPlainString());
                if (fact.currency() == null) statement.setNull(11, java.sql.Types.VARCHAR);
                else statement.setString(11, fact.currency());
                statement.setLong(12, fact.observedAt().toEpochMilli());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("USAGE_FACT_CONFLICT",
                        "usage fact was not persisted", failure);
            }
            return null;
        });
    }

    /** Upserts the latest budget snapshot for a scoped Run. */
    public void recordBudget(BudgetFact fact) {
        Objects.requireNonNull(fact, "budget fact must not be null");
        SqliteTransaction.execute(database, connection -> {
            ensureRunScope(connection, fact.organizationId(), fact.runId());
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO control_plane_budget_facts(
                        organization_id, run_id, used_actions, action_limit, currency, observed_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(organization_id, run_id) DO UPDATE SET
                        used_actions = excluded.used_actions,
                        action_limit = excluded.action_limit,
                        currency = excluded.currency,
                        observed_at = excluded.observed_at
                    WHERE excluded.observed_at >= control_plane_budget_facts.observed_at
                    """)) {
                statement.setString(1, fact.organizationId().value());
                statement.setString(2, fact.runId().value());
                statement.setLong(3, fact.usedActions());
                statement.setLong(4, fact.actionLimit());
                statement.setString(5, fact.currency());
                statement.setLong(6, fact.observedAt().toEpochMilli());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw new RepositoryException("BUDGET_FACT_CONFLICT",
                        "budget fact was not persisted", failure);
            }
            return null;
        });
    }

    public Optional<UsageFact> findUsage(StableId organizationId, StableId runId,
                                         StableId resultId) {
        if (organizationId == null || runId == null || resultId == null) return Optional.empty();
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT usage_fact_id, organization_id, run_id, action_id, result_id,
                           agent_instance_id, executor_id, input_tokens, output_tokens,
                           cost, currency, observed_at
                      FROM control_plane_usage_facts
                     WHERE organization_id=? AND run_id=? AND result_id=?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                statement.setString(3, resultId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    return Optional.of(readUsage(rows));
                }
            }
        });
    }

    public Optional<BudgetFact> findBudget(StableId organizationId, StableId runId) {
        if (organizationId == null || runId == null) return Optional.empty();
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT organization_id, run_id, used_actions, action_limit, currency, observed_at
                      FROM control_plane_budget_facts
                     WHERE organization_id=? AND run_id=?
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, runId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    return Optional.of(new BudgetFact(
                            new StableId(rows.getString("organization_id")),
                            new StableId(rows.getString("run_id")), rows.getLong("used_actions"),
                            rows.getLong("action_limit"), rows.getString("currency"),
                            Instant.ofEpochMilli(rows.getLong("observed_at"))));
                }
            }
        });
    }

    private static UsageFact readUsage(ResultSet rows) throws SQLException {
        String cost = rows.getString("cost");
        return new UsageFact(new StableId(rows.getString("usage_fact_id")),
                new StableId(rows.getString("organization_id")),
                new StableId(rows.getString("run_id")),
                new StableId(rows.getString("action_id")),
                new StableId(rows.getString("result_id")),
                new StableId(rows.getString("agent_instance_id")),
                new StableId(rows.getString("executor_id")), rows.getLong("input_tokens"),
                rows.getLong("output_tokens"), cost == null ? null : new BigDecimal(cost),
                rows.getString("currency"), Instant.ofEpochMilli(rows.getLong("observed_at")));
    }

    private static boolean existsUsage(Connection connection, StableId organizationId,
                                       StableId runId, StableId resultId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM control_plane_usage_facts
                 WHERE organization_id=? AND run_id=? AND result_id=?
                """)) {
            statement.setString(1, organizationId.value());
            statement.setString(2, runId.value());
            statement.setString(3, resultId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void ensureRunScope(Connection connection, StableId organizationId,
                                       StableId runId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT organization_id FROM control_plane_runs WHERE run_id=?")) {
            statement.setString(1, runId.value());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new RepositoryException("RUN_NOT_FOUND", "run is not found");
                if (!organizationId.value().equals(rows.getString(1))) {
                    throw new RepositoryException("ORGANIZATION_SCOPE_DENIED",
                            "organization and run scope do not match");
                }
            }
        }
    }

    public record UsageFact(StableId usageFactId, StableId organizationId, StableId runId,
                            StableId actionId, StableId resultId, StableId agentInstanceId,
                            StableId executorId, long inputTokens, long outputTokens,
                            BigDecimal cost, String currency, Instant observedAt) {
        public UsageFact {
            requireIds(usageFactId, organizationId, runId, actionId, resultId,
                    agentInstanceId, executorId);
            if (inputTokens < 0 || outputTokens < 0 || (cost != null && cost.signum() < 0)) {
                throw new IllegalArgumentException("usage values must be non-negative");
            }
            if (cost != null) currency = requireText(currency, "currency");
            else if (currency != null && currency.isBlank()) currency = null;
            observedAt = Objects.requireNonNull(observedAt, "observedAt");
        }
    }

    public record BudgetFact(StableId organizationId, StableId runId, long usedActions,
                             long actionLimit, String currency, Instant observedAt) {
        public BudgetFact {
            requireIds(organizationId, runId);
            if (usedActions < 0 || actionLimit < 0) {
                throw new IllegalArgumentException("budget values must be non-negative");
            }
            currency = requireText(currency, "currency");
            observedAt = Objects.requireNonNull(observedAt, "observedAt");
        }
    }

    private static void requireIds(StableId... values) {
        for (StableId value : values) Objects.requireNonNull(value, "usage fact id");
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
