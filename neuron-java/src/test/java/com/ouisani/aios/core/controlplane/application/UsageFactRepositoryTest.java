package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Durable usage/budget facts are scoped, idempotent and distinguish zero from unknown. */
class UsageFactRepositoryTest {

    private static final StableId ORG = new StableId("org-usage-test");
    private static final StableId RUN = new StableId("run-usage-test");
    private static final StableId RESULT = new StableId("result-usage-test");

    @TempDir
    Path tempDir;
    private SqliteConnectionFactory factory;

    @BeforeEach
    void migrateFreshDatabase() {
        factory = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("usage-facts.sqlite3")));
        new SqliteMigrationRunner(factory,
                com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations.all()).migrate();
    }

    @Test
    void recordsProviderFactsIdempotentlyAndKeepsNewestBudgetSnapshot() {
        seedRun();
        UsageFactRepository repository = new UsageFactRepository(factory);
        Instant firstObserved = Instant.parse("2026-08-25T00:00:10Z");
        UsageFactRepository.UsageFact usage = new UsageFactRepository.UsageFact(
                new StableId("usage-fact-test"), ORG, RUN, new StableId("action-usage-test"),
                RESULT, new StableId("agent-instance-usage-test"),
                new StableId("executor-usage-test"), 11, 7,
                new BigDecimal("0.0025"), "USD", firstObserved);

        repository.recordUsage(usage);
        repository.recordUsage(usage);

        assertEquals(usage, repository.findUsage(ORG, RUN, RESULT).orElseThrow());
        assertEquals(1, count("control_plane_usage_facts"));

        repository.recordBudget(new UsageFactRepository.BudgetFact(
                ORG, RUN, 0, 0, "actions", firstObserved));
        repository.recordBudget(new UsageFactRepository.BudgetFact(
                ORG, RUN, 3, 9, "actions", firstObserved.plusSeconds(1)));
        repository.recordBudget(new UsageFactRepository.BudgetFact(
                ORG, RUN, 1, 2, "actions", firstObserved.minusSeconds(1)));

        UsageFactRepository.BudgetFact budget = repository.findBudget(ORG, RUN).orElseThrow();
        assertEquals(3, budget.usedActions());
        assertEquals(9, budget.actionLimit());
        assertEquals("actions", budget.currency());
    }

    @Test
    void rejectsCrossOrganizationRunAndPreservesUnknownAsAbsence() {
        seedRun();
        UsageFactRepository repository = new UsageFactRepository(factory);
        assertTrue(repository.findUsage(ORG, RUN, RESULT).isEmpty());
        assertTrue(repository.findBudget(ORG, RUN).isEmpty());

        UsageFactRepository.UsageFact crossScope = new UsageFactRepository.UsageFact(
                new StableId("usage-cross-scope"), new StableId("org-other"), RUN,
                new StableId("action-cross-scope"), RESULT,
                new StableId("agent-instance-cross-scope"), new StableId("executor-cross-scope"),
                0, 0, BigDecimal.ZERO, "USD", Instant.EPOCH);
        UsageFactRepository.RepositoryException failure = assertThrows(
                UsageFactRepository.RepositoryException.class,
                () -> repository.recordUsage(crossScope));
        assertTrue(failure.getMessage().contains("ORGANIZATION_SCOPE_DENIED"));
    }

    private void seedRun() {
        SqliteTransaction.execute(factory, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES (?, 'Usage Test', 'ACTIVE', NULL, 0, 0, 0)
                    """)) {
                statement.setString(1, ORG.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('resource-usage-test', ?, 'FILE', '/tmp/usage-test', 1, 0,
                            '[]', NULL, 'TEST', 0, 0, 0)
                    """)) {
                statement.setString(1, ORG.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-usage-test', ?, 1, '[]', '["resource-usage-test"]', 'DENY', 0)
                    """)) {
                statement.setString(1, ORG.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                              policy_set_id, policy_version, goal,
                                              artifact_contract_json, acceptance_conditions_json,
                                              status, latest_plan_version, confirmed_plan_version,
                                              version, created_at, updated_at)
                    VALUES ('mission-usage-test', ?, 'resource-usage-test', 'policy-usage-test', 1,
                            'usage test', '[]', '[]', 'DRAFT', NULL, NULL, 0, 0, 0)
                    """)) {
                statement.setString(1, ORG.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-usage-test', 1, 'TEMPLATE', '[]', 0)
                    """)) {
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES (?, ?, 'mission-usage-test', 1, 'usage-test-key', 'SUBMITTED', 0, 0)
                    """)) {
                statement.setString(1, RUN.value());
                statement.setString(2, ORG.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO execution_result_facts(
                        result_id, organization_id, run_id, node_id, route_decision_id,
                        delegation_id, policy_decision_id, approval_id, action_id,
                        agent_instance_id, executor_id, result_status, summary, observed_at)
                    VALUES (?, ?, ?, 'node-usage-test', 'route-usage-test', 'delegation-usage-test',
                            'policy-decision-usage-test', NULL, 'action-usage-test',
                            'agent-instance-usage-test', 'executor-usage-test', 'SUCCEEDED',
                            'structured result', 10)
                    """)) {
                statement.setString(1, RESULT.value());
                statement.setString(2, ORG.value());
                statement.setString(3, RUN.value());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private long count(String table) {
        return SqliteTransaction.execute(factory, connection -> {
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        });
    }
}
