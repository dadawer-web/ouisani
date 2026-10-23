package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.llm.ProviderCallContext;
import com.ouisani.aios.core.llm.ProviderCircuitKey;
import com.ouisani.aios.core.llm.ProviderCircuitSnapshot;
import com.ouisani.aios.core.llm.ProviderCircuitState;
import com.ouisani.aios.core.llm.ProviderFailureCategory;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-05: a provider circuit pauses a durable node exactly once. */
class ProviderCircuitIncidentCoordinatorTest {

    private static final Instant NOW = Instant.parse("2026-08-28T04:00:00Z");
    private static final StableId ORG = new StableId("org-provider-incident");
    private static final StableId RUN = new StableId("run-provider-incident");
    private static final StableId NODE = new StableId("node-provider-incident");
    private static final StableId MISSION = new StableId("mission-provider-incident");
    private static final StableId SPACE = new StableId("space-provider-incident");
    private static final StableId POLICY = new StableId("policy-provider-incident");
    private static final ProviderCircuitKey KEY =
            new ProviderCircuitKey("fake-provider", "account-fingerprint", "model-a");

    @TempDir
    Path tempDir;

    @Test
    void providerOpenIsDurableScopedAndConcurrentNotificationsPauseOneNodeOnce()
            throws Exception {
        SqliteConnectionFactory database = database();
        IncidentRepository incidents = new IncidentRepository(database);
        RuntimeStateRepository runtime = new RuntimeStateRepository(database);
        SqliteRunControlJournal sqliteJournal = new SqliteRunControlJournal(database);
        List<RunControlJournal.AppendResult> journalWrites = new ArrayList<>();
        RunControlJournal journal = new RunControlJournal() {
            @Override
            public long nextSequence(StableId organizationId, StableId runId) {
                return sqliteJournal.nextSequence(organizationId, runId);
            }

            @Override
            public AppendResult append(com.ouisani.aios.core.controlplane.event.EventEnvelope event,
                                       com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord evidence) {
                AppendResult result = sqliteJournal.append(event, evidence);
                synchronized (journalWrites) {
                    journalWrites.add(result);
                }
                return result;
            }
        };
        List<ControlPlaneEvent> published = new ArrayList<>();
        DomainEventPublisher publisher = event -> {
            synchronized (published) {
                published.add(event);
            }
            return new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        };
        ProviderCircuitIncidentCoordinator coordinator = new ProviderCircuitIncidentCoordinator(
                incidents, runtime, journal, publisher, java.time.Clock.fixed(NOW,
                        java.time.ZoneOffset.UTC));
        ProviderCircuitSnapshot snapshot = new ProviderCircuitSnapshot(KEY,
                ProviderCircuitState.OPEN, NOW, NOW.plusSeconds(30), 1, 0,
                ProviderFailureCategory.RATE_LIMITED, "provider-request-1", "HTTP_429", NOW, 1);
        ProviderCallContext context = new ProviderCallContext(ORG, RUN, NODE,
                new StableId("agent-provider-incident"),
                new StableId("profile-provider-incident"),
                new StableId("executor-provider-incident"), MISSION, SPACE,
                new StableId("action-provider-incident"), "llm.inference");

        assertEquals(NodeRunLifecycleState.RUNNING,
                runtime.ensureNode(ORG, RUN, NODE).orElseThrow().state());
        coordinator.onOpened(snapshot, context);
        coordinator.onOpened(snapshot, context);
        assertEquals(1, incidents.findAllGlobal().size());
        Incident incident = incidents.findAllGlobal().getFirst();
        assertEquals("PROVIDER_CIRCUIT_OPEN", incident.type().name());
        assertEquals(KEY.stableValue(), incident.impact().providerKey());
        assertTrue(incident.recommendedAction().contains("Retry-After"));

        int workers = 8;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<?>> calls = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                calls.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(go.await(5, TimeUnit.SECONDS));
                    coordinator.onAffected(snapshot, context);
                    return null;
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> call : calls) call.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        RuntimeStateRepository.NodeStateSnapshot node = runtime.findNode(ORG, RUN, NODE)
                .orElseThrow();
        assertEquals(NodeRunLifecycleState.WAITING_PROVIDER, node.state(),
                () -> "journal writes=" + journalWrites);
        assertEquals(2, node.lastEventSequence());
        assertEquals(1, journalWrites.stream().filter(RunControlJournal.AppendResult::accepted).count());
        List<Incident> scoped = incidents.findAllForNode(ORG, RUN, NODE);
        assertEquals(1, scoped.size());
        assertEquals(RUN, scoped.getFirst().impact().runId());
        assertEquals(NODE, scoped.getFirst().impact().nodeId());
        assertEquals(KEY.stableValue(), scoped.getFirst().impact().providerKey());
        assertEquals(1, scoped.getFirst().evidenceRefs().size());
        assertEquals(1L, count(database,
                "SELECT COUNT(*) FROM timeline_events WHERE run_id = '" + RUN.value()
                        + "' AND event_type = 'ERROR'"));
        assertEquals(1L, count(database,
                "SELECT COUNT(*) FROM evidence_records WHERE run_id = '" + RUN.value()
                        + "' AND kind = 'PROVIDER_CIRCUIT_OPEN'"));
        assertEquals(1L, count(database,
                "SELECT COUNT(*) FROM transactional_outbox WHERE channel = 'controlplane.error'"));
        assertEquals(1, published.stream().filter(event ->
                event.envelope().type() == ControlPlaneEvent.Type.INCIDENT_OPENED).count());
        assertEquals(EvidenceStatus.EVIDENCE_GAP,
                SqliteTransaction.execute(database, connection -> {
                    try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT status FROM evidence_records WHERE kind = 'PROVIDER_CIRCUIT_OPEN'")) {
                        try (var rows = statement.executeQuery()) {
                            assertTrue(rows.next());
                            return EvidenceStatus.valueOf(rows.getString(1));
                        }
                    }
                }));
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("provider-incident.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedRun(database);
        return database;
    }

    private static void seedRun(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            execute(connection, """
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-provider-incident', 'Provider Incident Org', 'ACTIVE', NULL,
                            0, 0, 0)
                    """);
            execute(connection, """
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-provider-incident', 'org-provider-incident', 'file', '.', 1, 0,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            execute(connection, """
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-provider-incident', 'org-provider-incident', 1, '[]',
                            '["space-provider-incident"]', 'DENY', 0)
                    """);
            execute(connection, """
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                              policy_set_id, policy_version, goal,
                                              artifact_contract_json, acceptance_conditions_json, status,
                                              latest_plan_version, confirmed_plan_version, version,
                                              created_at, updated_at)
                    VALUES ('mission-provider-incident', 'org-provider-incident',
                            'space-provider-incident', 'policy-provider-incident', 1,
                            'provider incident test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            execute(connection, """
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-provider-incident', 1, 'TEMPLATE', '[]', 0)
                    """);
            execute(connection, """
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-provider-incident', 'org-provider-incident',
                            'mission-provider-incident', 1, 'provider-incident-run', 'RUNNING', 0, 0)
                    """);
            execute(connection, """
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-provider-incident', 'node-provider-incident', 'RUNNING', 0, 0)
                    """);
            return null;
        });
    }

    private static void execute(Connection connection, String sql) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

    private static long count(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (var rows = connection.createStatement().executeQuery(sql)) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }
}
