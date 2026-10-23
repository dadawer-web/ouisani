package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentImpact;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentStatus;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentType;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentRepositoryTest {

    @TempDir
    Path tempDir;

    @Test
    void duplicateAlertsAggregateByOrganizationAndPersistRunAssociationsAndEvents() {
        SqliteConnectionFactory database = database("incidents.sqlite3");
        IncidentRepository repository = new IncidentRepository(database);
        StableId organization = new StableId("org-incidents");
        StableId otherOrganization = new StableId("org-other-incidents");
        StableId executor = new StableId("executor-incidents");
        StableId run = new StableId("run-incidents");
        StableId node = new StableId("node-incidents");
        StableId agent = new StableId("agent-incidents");
        StableId lease = new StableId("lease-incidents");
        String key = "executor/executor-incidents/heartbeat";
        Instant first = Instant.ofEpochMilli(1_000);
        IncidentRepository.MutationResult created = repository.openOrUpdate(commandWithImpact(
                "incident-1", key, new IncidentImpact(organization, run, executor, node,
                        agent, lease, "heartbeat"), IncidentSeverity.WARNING, first));
        assertEquals(IncidentRepository.Outcome.CREATED, created.outcome());
        assertEquals(agent, created.value().impact().agentInstanceId());
        assertEquals(lease, created.value().impact().leaseId());
        assertEquals(1, count(database, "timeline_events", "event_type = 'INCIDENT_OPENED'"));
        assertEquals(1, count(database, "transactional_outbox", "status = 'PENDING'"));

        IncidentRepository.MutationResult updated = repository.openOrUpdate(commandWithImpact(
                "incident-2", key, new IncidentImpact(organization, run, executor, node,
                        agent, lease, "heartbeat"), IncidentSeverity.CRITICAL,
                Instant.ofEpochMilli(2_000)));
        assertEquals(IncidentRepository.Outcome.UPDATED, updated.outcome());
        assertEquals(1, repository.findAllScoped(organization).size());
        assertEquals(IncidentSeverity.CRITICAL, repository.findAllScoped(organization).getFirst().severity());
        assertEquals(1, repository.findAllForRun(organization, run).size());
        assertEquals(1, repository.findAllForNode(organization, run, node).size());
        assertEquals(1, repository.findAllForLease(organization, run, lease).size());
        assertEquals(1, count(database, "timeline_events", "event_type = 'INCIDENT_UPDATED'"));
        assertEquals(2, scalar(database,
                "SELECT MAX(sequence) FROM timeline_events WHERE run_id = 'run-incidents'"));

        IncidentRepository.MutationResult duplicate = repository.openOrUpdate(commandWithImpact(
                "incident-3", key, new IncidentImpact(organization, run, executor, node,
                        agent, lease, "heartbeat"), IncidentSeverity.CRITICAL,
                Instant.ofEpochMilli(2_000)));
        assertEquals(IncidentRepository.Outcome.IDEMPOTENT, duplicate.outcome());
        assertEquals(2, count(database, "timeline_events", "event_type LIKE 'INCIDENT_%'"));

        IncidentRepository.MutationResult aggregated = repository.openOrUpdate(commandWithImpact(
                "incident-4", key, new IncidentImpact(organization, run, executor, node,
                        agent, lease, "heartbeat"), IncidentSeverity.CRITICAL,
                Instant.ofEpochMilli(3_000)));
        assertEquals(IncidentRepository.Outcome.UPDATED, aggregated.outcome());
        assertTrue(!aggregated.eventPersisted(), "a duplicate observation must not create an event storm");
        assertEquals(3, aggregated.value().occurrenceCount());
        assertEquals(2, count(database, "timeline_events", "event_type LIKE 'INCIDENT_%'"));

        // The same external key is independent in another organization.
        IncidentRepository.MutationResult other = repository.openOrUpdate(commandWithImpact(
                "incident-other", key, new IncidentImpact(otherOrganization, null, executor, null,
                        "heartbeat"), IncidentSeverity.WARNING, Instant.ofEpochMilli(1_000)));
        assertEquals(IncidentRepository.Outcome.CREATED, other.outcome());
        assertEquals(1, repository.findAllScoped(organization).size());
        assertEquals(1, repository.findAllScoped(otherOrganization).size());
        assertTrue(repository.findScoped(otherOrganization, created.value().incidentId()).isEmpty());
        assertTrue(repository.findAllGlobal().isEmpty());
    }

    @Test
    void lifecycleUsesCasAndResolvedIncidentCannotBeChangedByOperator() {
        SqliteConnectionFactory database = database("lifecycle.sqlite3");
        IncidentRepository repository = new IncidentRepository(database);
        StableId organization = new StableId("org-lifecycle");
        IncidentRepository.MutationResult created = repository.openOrUpdate(command(
                "incident-lifecycle", "lifecycle/heartbeat", organization,
                new StableId("executor-lifecycle"), IncidentSeverity.WARNING,
                Instant.ofEpochMilli(1_000)));
        StableId incidentId = created.value().incidentId();

        IncidentRepository.MutationResult acknowledged = repository.acknowledge(
                new IncidentRepository.AcknowledgeCommand(organization, incidentId,
                        "operator-1", Instant.ofEpochMilli(3_000)));
        assertEquals(IncidentStatus.ACKNOWLEDGED, acknowledged.value().status());
        assertEquals(1, acknowledged.value().version());
        assertEquals(IncidentRepository.Outcome.CONFLICT, repository.resolve(
                new IncidentRepository.ResolveCommand(organization, incidentId,
                        Instant.ofEpochMilli(4_000), 0L)).outcome());
        assertEquals(IncidentRepository.Outcome.IDEMPOTENT, repository.acknowledge(
                new IncidentRepository.AcknowledgeCommand(organization, incidentId,
                        "operator-1", Instant.ofEpochMilli(3_001))).outcome());

        assertEquals(IncidentRepository.Outcome.NOT_FOUND, repository.resolve(
                new IncidentRepository.ResolveCommand(new StableId("other-org"), incidentId,
                        Instant.ofEpochMilli(4_000))).outcome());
        assertEquals(IncidentStatus.RESOLVED, repository.resolve(
                new IncidentRepository.ResolveCommand(organization, incidentId,
                        Instant.ofEpochMilli(4_000))).value().status());
        assertEquals(IncidentRepository.Outcome.REJECTED, repository.acknowledge(
                new IncidentRepository.AcknowledgeCommand(organization, incidentId,
                        "operator-2", Instant.ofEpochMilli(5_000))).outcome());
        assertEquals(IncidentRepository.Outcome.IDEMPOTENT, repository.resolve(
                new IncidentRepository.ResolveCommand(organization, incidentId,
                        Instant.ofEpochMilli(5_001))).outcome());
        assertEquals(3, count(database, "timeline_events", "event_type LIKE 'INCIDENT_%'"));
        assertEquals(IncidentStatus.RESOLVED, new IncidentRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                        tempDir.resolve("lifecycle.sqlite3")))).find(organization, incidentId)
                .orElseThrow().status());
    }

    @Test
    void factAndTimelineOutboxRollbackTogetherOnWriteFailure() {
        SqliteConnectionFactory database = database("rollback.sqlite3");
        IncidentRepository failing = new IncidentRepository(database,
                (operation, incident) -> { throw new IllegalStateException("injected failure"); });
        assertThrows(IllegalStateException.class, () -> failing.openOrUpdate(command(
                "incident-rollback", "rollback/key", new StableId("org-rollback"),
                new StableId("executor-rollback"), IncidentSeverity.HIGH,
                Instant.ofEpochMilli(1_000))));
        assertEquals(0, count(database, "incidents", null));
        assertEquals(0, count(database, "timeline_events", "event_type LIKE 'INCIDENT_%'"));
        assertEquals(0, count(database, "transactional_outbox", "channel LIKE 'controlplane.incident_%'"));
    }

    @Test
    void v36FactsUpgradeWithoutChangingPublishedMigrationAndAssociationsAreValidated() {
        SqliteConnectionFactory database = database("upgrade.sqlite3");
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all().stream()
                .filter(migration -> migration.version() <= 36).toList()).migrate();
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO incidents(
                        incident_id, incident_key, type, severity, status,
                        organization_id, run_id, executor_id, node_id, current_action,
                        evidence_refs_json, recommended_action, first_observed_at,
                        last_observed_at, acknowledged_by, acknowledged_at, resolved_at,
                        version, updated_at)
                    VALUES ('legacy-incident', 'legacy/key', 'EXECUTOR_OFFLINE', 'HIGH', 'OPEN',
                            'org-upgrade', NULL, 'executor-upgrade', NULL, 'offline', '[]',
                            'inspect', 1000, 1000, NULL, NULL, NULL, 0, 1000)
                    """)) {
                statement.executeUpdate();
            }
            return null;
        });
        new IncidentRepository(database);
        Incident upgraded = new IncidentRepository(database)
                .findScoped(new StableId("org-upgrade"), new StableId("legacy-incident"))
                .orElseThrow();
        assertTrue(upgraded.impact().agentInstanceId() == null);
        assertTrue(upgraded.impact().leaseId() == null);
        assertEquals(ControlPlaneMigrations.all().getLast().version(),
                new SqliteMigrationRunner(database, ControlPlaneMigrations.all())
                .migrate().latestVersion());
        assertThrows(IllegalArgumentException.class,
                () -> new IncidentImpact(new StableId("org"), null, null,
                        new StableId("node"), "invalid"));
        assertThrows(NullPointerException.class, () -> new IncidentRepository(database)
                .findAllScoped(null));
    }

    private static IncidentRepository.OpenCommand command(String incidentId, String key,
                                                            StableId organization,
                                                            StableId executor,
                                                            IncidentSeverity severity,
                                                            Instant observedAt) {
        return new IncidentRepository.OpenCommand(new StableId(incidentId), key,
                IncidentType.EXECUTOR_HEARTBEAT_MISSED, severity,
                new IncidentImpact(organization, null, executor, null, "heartbeat"),
                List.of(), "检查 Executor 心跳", observedAt);
    }

    private static IncidentRepository.OpenCommand commandWithImpact(String incidentId, String key,
                                                                     IncidentImpact impact,
                                                                     IncidentSeverity severity,
                                                                     Instant observedAt) {
        return new IncidentRepository.OpenCommand(new StableId(incidentId), key,
                IncidentType.EXECUTOR_HEARTBEAT_MISSED, severity, impact,
                List.of(), "检查 Executor 心跳", observedAt);
    }

    private SqliteConnectionFactory database(String fileName) {
        return new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(tempDir.resolve(fileName)));
    }

    private static long count(SqliteConnectionFactory database, String table, String predicate) {
        String where = predicate == null ? "" : " WHERE " + predicate;
        return scalar(database, "SELECT COUNT(*) FROM " + table + where);
    }

    private static long scalar(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }
}
