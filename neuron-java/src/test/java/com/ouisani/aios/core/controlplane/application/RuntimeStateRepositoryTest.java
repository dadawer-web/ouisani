package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.RunLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigration;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-01-A: Run/NodeRun durable state, CAS and transaction-bound events. */
class RuntimeStateRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-08-27T04:00:00Z");
    private static final StableId ORG = new StableId("org-runtime-state");
    private static final StableId OTHER_ORG = new StableId("org-runtime-state-other");
    private static final StableId RUN = new StableId("run-runtime-state");
    private static final StableId OTHER_RUN = new StableId("run-runtime-state-other");
    private static final StableId NODE = new StableId("node-runtime-state");
    private static final StableId OTHER_NODE = new StableId("node-runtime-state-other");
    private static final StableId MISSION = new StableId("mission-runtime-state");
    private static final StableId OTHER_MISSION = new StableId("mission-runtime-state-other");
    private static final StableId SPACE = new StableId("space-runtime-state");
    private static final StableId OTHER_SPACE = new StableId("space-runtime-state-other");
    private static final StableId POLICY = new StableId("policy-runtime-state");
    private static final StableId OTHER_POLICY = new StableId("policy-runtime-state-other");

    @TempDir
    Path tempDir;

    @Test
    void legalTransitionsPersistTimelineAndReloadFromRuntimeFacts() {
        SqliteConnectionFactory database = database();
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        assertEquals(RunLifecycleState.SUBMITTED,
                repository.ensureRun(ORG, RUN).orElseThrow().state());
        assertEquals(NodeRunLifecycleState.PENDING,
                repository.ensureNode(ORG, RUN, NODE).orElseThrow().state());

        RuntimeStateRepository.TransitionResult started = repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 0,
                        RunLifecycleState.RUNNING, "RUN_STARTED", event("event-run-start", 1,
                        ORG, RUN, null, "run.progress", Map.of("phase", "RUNNING"))));
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, started.outcome());
        assertEquals(1, started.runState().orElseThrow().version());

        assertEquals(RuntimeStateRepository.Outcome.APPLIED, repository.transitionNode(
                new RuntimeStateRepository.NodeTransition(ORG, RUN, NODE, 0,
                        NodeRunLifecycleState.NOT_STARTED, "NODE_QUEUED",
                        event("event-node-queued", 2, ORG, RUN, NODE, "node.progress",
                                Map.of("state", "NOT_STARTED")))).outcome());
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, repository.transitionNode(
                new RuntimeStateRepository.NodeTransition(ORG, RUN, NODE, 1,
                        NodeRunLifecycleState.RUNNING, "NODE_STARTED",
                        event("event-node-started", 3, ORG, RUN, NODE, "node.progress",
                                Map.of("state", "RUNNING")))).outcome());
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, repository.transitionNode(
                new RuntimeStateRepository.NodeTransition(ORG, RUN, NODE, 2,
                        NodeRunLifecycleState.SUCCEEDED, "NODE_DONE",
                        event("event-node-done", 4, ORG, RUN, NODE, "node.progress",
                                Map.of("state", "SUCCEEDED")))).outcome());
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 1,
                        RunLifecycleState.SUCCEEDED, "RUN_DONE", event("event-run-done", 5,
                        ORG, RUN, null, "run.completed", Map.of("phase", "SUCCEEDED"))))
                .outcome());

        RuntimeStateRepository reloaded = new RuntimeStateRepository(database);
        RuntimeStateRepository.RunStateSnapshot run = reloaded.findRun(ORG, RUN).orElseThrow();
        assertEquals(RunLifecycleState.SUCCEEDED, run.state());
        assertEquals(2, run.version());
        assertEquals(5, run.lastEventSequence());
        assertEquals(NodeRunLifecycleState.SUCCEEDED,
                reloaded.findNode(ORG, RUN, NODE).orElseThrow().state());
        assertEquals(5, count(database, "SELECT COUNT(*) FROM timeline_events WHERE run_id = '"
                + RUN.value() + "'"));
        assertEquals(5, count(database, "SELECT COUNT(*) FROM transactional_outbox"));
    }

    @Test
    void terminalAndIllegalTransitionsCannotRegressState() {
        SqliteConnectionFactory database = database();
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        repository.ensureRun(ORG, RUN);
        RuntimeStateRepository.RunTransition start = new RuntimeStateRepository.RunTransition(
                ORG, RUN, 0, RunLifecycleState.RUNNING, "RUN_STARTED",
                event("event-regression-start", 1, ORG, RUN, null, "run.progress",
                        Map.of("phase", "RUNNING")));
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, repository.transitionRun(start).outcome());
        RuntimeStateRepository.TransitionResult terminal = repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 1,
                        RunLifecycleState.SUCCEEDED, "RUN_DONE",
                        event("event-regression-done", 2, ORG, RUN, null, "run.completed",
                                Map.of("phase", "SUCCEEDED"))));
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, terminal.outcome());

        RuntimeStateRepository.TransitionResult rejected = repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 2,
                        RunLifecycleState.RUNNING, "ILLEGAL_REGRESSION",
                        event("event-regression-illegal", 3, ORG, RUN, null, "run.progress",
                                Map.of("phase", "RUNNING"))));
        assertEquals(RuntimeStateRepository.Outcome.REJECTED, rejected.outcome());
        assertEquals("RUN_INVALID_STATE_TRANSITION", rejected.reasonCode());
        assertEquals(RunLifecycleState.SUCCEEDED,
                repository.findRun(ORG, RUN).orElseThrow().state());
        assertEquals(2, count(database, "SELECT COUNT(*) FROM timeline_events WHERE run_id = '"
                + RUN.value() + "'"));
    }

    @Test
    void staleCasDuplicateEventAndOutOfOrderEventAreRejectedSafely() {
        SqliteConnectionFactory database = database();
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        repository.ensureRun(ORG, RUN);
        EventEnvelope firstEvent = event("event-cas-start", 1, ORG, RUN, null, "run.progress",
                Map.of("phase", "RUNNING"));
        RuntimeStateRepository.RunTransition first = new RuntimeStateRepository.RunTransition(
                ORG, RUN, 0, RunLifecycleState.RUNNING, "RUN_STARTED", firstEvent);
        assertEquals(RuntimeStateRepository.Outcome.APPLIED, repository.transitionRun(first).outcome());
        assertEquals(RuntimeStateRepository.Outcome.IDEMPOTENT,
                repository.transitionRun(first).outcome());

        RuntimeStateRepository.TransitionResult stale = repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 0,
                        RunLifecycleState.BLOCKED, "STALE_WRITER",
                        event("event-cas-stale", 2, ORG, RUN, null, "run.progress",
                                Map.of("phase", "BLOCKED"))));
        assertEquals(RuntimeStateRepository.Outcome.CONFLICT, stale.outcome());
        assertEquals("RUN_VERSION_CONFLICT", stale.reasonCode());

        RuntimeStateRepository.TransitionResult outOfOrder = repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 1,
                        RunLifecycleState.BLOCKED, "OUT_OF_ORDER",
                        event("event-cas-gap", 4, ORG, RUN, null, "run.progress",
                                Map.of("phase", "BLOCKED"))));
        assertEquals(RuntimeStateRepository.Outcome.CONFLICT, outOfOrder.outcome());
        assertEquals("RUN_EVENT_SEQUENCE_CONFLICT", outOfOrder.reasonCode());
        assertEquals(1, count(database, "SELECT COUNT(*) FROM timeline_events WHERE run_id = '"
                + RUN.value() + "'"));
    }

    @Test
    void scopeQueriesCannotCrossOrganizationsAndStartupScanDoesNotResume() {
        SqliteConnectionFactory database = database();
        seedRun(database, OTHER_ORG, OTHER_MISSION, OTHER_SPACE, OTHER_POLICY, OTHER_RUN, OTHER_NODE,
                "RUNNING");
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        repository.ensureRun(ORG, RUN);
        repository.ensureRun(OTHER_ORG, OTHER_RUN);

        assertTrue(repository.findRun(ORG, OTHER_RUN).isEmpty());
        assertTrue(repository.findNode(ORG, OTHER_RUN, OTHER_NODE).isEmpty());
        List<RuntimeStateRepository.RunStateSnapshot> candidates =
                repository.findNonTerminalRuns(OTHER_ORG);
        assertEquals(1, candidates.size());
        assertEquals(RunLifecycleState.RUNNING, candidates.getFirst().state());
        assertFalse(candidates.getFirst().state().terminal());
        assertEquals(RunLifecycleState.RUNNING,
                repository.findRun(OTHER_ORG, OTHER_RUN).orElseThrow().state(),
                "startup scan is observation only; no implicit resume or mutation");
    }

    @Test
    void crossScopeEventIsRejectedBeforeAnyWrite() {
        SqliteConnectionFactory database = database();
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        repository.ensureRun(ORG, RUN);
        RuntimeStateRepository.TransitionResult result = repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 0,
                        RunLifecycleState.RUNNING, "CROSS_SCOPE",
                        event("event-cross-scope", 1, OTHER_ORG, OTHER_RUN, null, "run.progress",
                                Map.of("phase", "RUNNING"))));
        assertEquals(RuntimeStateRepository.Outcome.REJECTED, result.outcome());
        assertEquals("RUN_EVENT_SCOPE_MISMATCH", result.reasonCode());
        assertEquals(0, count(database, "SELECT COUNT(*) FROM timeline_events"));
    }

    @Test
    void outboxFailureRollsBackRuntimeStateAndTimelineTogether() {
        SqliteConnectionFactory database = database();
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        repository.ensureRun(ORG, RUN);
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO timeline_events(
                        event_id, schema_version, event_type, sequence, event_timestamp,
                        payload_json, created_at)
                    VALUES ('preexisting-event', '1.0', 'ERROR', 0, 0, '{}', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO transactional_outbox(
                        outbox_id, event_id, channel, payload_json, created_at, status)
                    VALUES ('runtime-outbox-event-transaction-failure', 'preexisting-event',
                            'test', '{}', 0, 'PENDING')
                    """);
            return null;
        });

        EventEnvelope event = event("event-transaction-failure", 1, ORG, RUN, null,
                "run.progress", Map.of("phase", "RUNNING"));
        assertThrows(RuntimeException.class, () -> repository.transitionRun(
                new RuntimeStateRepository.RunTransition(ORG, RUN, 0,
                        RunLifecycleState.RUNNING, "RUN_STARTED", event)));

        RuntimeStateRepository.RunStateSnapshot unchanged = repository.findRun(ORG, RUN)
                .orElseThrow();
        assertEquals(RunLifecycleState.SUBMITTED, unchanged.state());
        assertEquals(0, unchanged.version());
        assertEquals(0, unchanged.lastEventSequence());
        assertEquals(0, count(database, "SELECT COUNT(*) FROM timeline_events "
                + "WHERE event_id = 'event-transaction-failure'"));
        assertEquals(1, count(database, "SELECT COUNT(*) FROM transactional_outbox "
                + "WHERE outbox_id = 'runtime-outbox-event-transaction-failure'"));
    }

    @Test
    void migrationBackfillsExistingRunAndNodeFactsWithoutChangingLegacyRows() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("runtime-state-upgrade.sqlite3")));
        List<SqliteMigration> beforeRuntimeFacts = ControlPlaneMigrations.all().stream()
                .filter(migration -> migration.version() < 32)
                .toList();
        new SqliteMigrationRunner(database, beforeRuntimeFacts).migrate();
        seedRun(database, ORG, MISSION, SPACE, POLICY, RUN, NODE, "RUNNING");

        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        RuntimeStateRepository repository = new RuntimeStateRepository(database);
        assertEquals(RunLifecycleState.RUNNING,
                repository.findRun(ORG, RUN).orElseThrow().state());
        assertEquals(NodeRunLifecycleState.PENDING,
                repository.findNode(ORG, RUN, NODE).orElseThrow().state());
        assertEquals("RUNNING", legacyStatus(database, "control_plane_runs", "run_id", RUN));
        assertEquals("PENDING", legacyStatus(database, "run_nodes", "run_id", RUN));
    }

    private EventEnvelope event(String eventId, long sequence, StableId organizationId,
                                StableId runId, StableId nodeId, String kind,
                                Map<String, String> fields) {
        return new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, NOW, "runtime-state-test",
                new EventPayload.Data(kind, fields), organizationId, null, null, null,
                organizationId.equals(OTHER_ORG) ? OTHER_SPACE : SPACE,
                organizationId.equals(OTHER_ORG) ? OTHER_MISSION : MISSION,
                runId, nodeId, organizationId.equals(OTHER_ORG) ? OTHER_POLICY : POLICY);
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("runtime-state.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedRun(database, ORG, MISSION, SPACE, POLICY, RUN, NODE, "SUBMITTED");
        return database;
    }

    private void seedRun(SqliteConnectionFactory database, StableId organizationId,
                         StableId missionId, StableId resourceSpaceId, StableId policyId,
                         StableId runId, StableId nodeId, String status) {
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES (?, ?, 'ACTIVE', ?, 0, 0, 0)
                    """)) {
                statement.setString(1, organizationId.value());
                statement.setString(2, "Runtime " + organizationId.value());
                statement.setString(3, policyId.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES (?, ?, 'file', '.', 1, 0, '[]', NULL, 'test', 0, 0, 0)
                    """)) {
                statement.setString(1, resourceSpaceId.value());
                statement.setString(2, organizationId.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES (?, ?, 1, '[]', ?, 'DENY', 0)
                    """)) {
                statement.setString(1, policyId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, "[\"" + resourceSpaceId.value() + "\"]");
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                              policy_set_id, policy_version, goal,
                                              artifact_contract_json, acceptance_conditions_json, status,
                                              latest_plan_version, confirmed_plan_version, version,
                                              created_at, updated_at)
                    VALUES (?, ?, ?, ?, 1, 'runtime state test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """)) {
                statement.setString(1, missionId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, resourceSpaceId.value());
                statement.setString(4, policyId.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES (?, 1, 'TEMPLATE', '[]', 0)
                    """)) {
                statement.setString(1, missionId.value());
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES (?, ?, ?, 1, ?, ?, 0, 0)
                    """)) {
                statement.setString(1, runId.value());
                statement.setString(2, organizationId.value());
                statement.setString(3, missionId.value());
                statement.setString(4, "idempotency-" + runId.value());
                statement.setString(5, status);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES (?, ?, 'PENDING', 0, 0)
                    """)) {
                statement.setString(1, runId.value());
                statement.setString(2, nodeId.value());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private static long count(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (var rows = connection.createStatement().executeQuery(sql)) {
                rows.next();
                return rows.getLong(1);
            }
        });
    }

    private static String legacyStatus(SqliteConnectionFactory database, String table,
                                       String idColumn, StableId id) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT status FROM " + table + " WHERE " + idColumn + " = ?")) {
                statement.setString(1, id.value());
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    return rows.getString(1);
                }
            }
        });
    }
}
