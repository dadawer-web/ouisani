package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLeaseLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-01-B: durable AgentInstance/ExecutionLease facts and stale-callback boundary. */
class RuntimeAgentLeaseRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-08-27T04:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void newMigrationBackfillsLegacyAgentWithExplicitIdentityGap() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("legacy-agent-upgrade.sqlite3")));
        List<com.ouisani.aios.core.persistence.sqlite.SqliteMigration> beforeAgentFacts =
                ControlPlaneMigrations.all().stream()
                        .filter(migration -> migration.version() < 33)
                        .toList();
        new SqliteMigrationRunner(database, beforeAgentFacts).migrate();
        Fixture fixture = seed(database, "legacy");

        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status,
                                                created_at, updated_at)
                    VALUES (?, ?, ?, ?, NULL, 'RUNNING', ?, ?)
                    """)) {
                statement.setString(1, "legacy-agent");
                statement.setString(2, fixture.run.value());
                statement.setString(3, fixture.node.value());
                statement.setString(4, fixture.profile.value());
                statement.setLong(5, NOW.toEpochMilli());
                statement.setLong(6, NOW.toEpochMilli());
                statement.executeUpdate();
            }
            return null;
        });

        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        RuntimeAgentLeaseRepository repository = new RuntimeAgentLeaseRepository(database);
        var fact = repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                new StableId("legacy-agent")).orElseThrow();
        assertEquals(AgentInstanceLifecycleState.RUNNING, fact.state());
        assertEquals("LEGACY_IDENTITY_INCOMPLETE", fact.identityGapCode());
        assertFalse(fact.identityComplete());
        assertEquals("RUNNING", legacyStatus(database, "agent_instances",
                "agent_instance_id", new StableId("legacy-agent")));
    }

    @Test
    void routeStartAndResultCommitAgentAndLeaseFactsWithJournal() {
        SqliteConnectionFactory database = database();
        Fixture fixture = seed(database, "lifecycle");
        RuntimeAgentLeaseRepository repository = new RuntimeAgentLeaseRepository(database);

        assertTrue(repository.append(route(fixture, 1, NOW, "route-lifecycle", "agent-lifecycle",
                "lease-lifecycle", policyLease(fixture, "lifecycle"), "run.node.routed"),
                evidence(fixture, "route-lifecycle", NOW)).accepted());
        var created = repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                new StableId("agent-lifecycle")).orElseThrow();
        assertEquals(AgentInstanceLifecycleState.CREATED, created.state());
        assertEquals(0, created.version());
        assertEquals(1, created.lastEventSequence());
        assertEquals(ExecutionLeaseLifecycleState.ISSUED,
                repository.findLease(fixture.organization, fixture.run, fixture.node,
                        new StableId("lease-lifecycle")).orElseThrow().state());

        assertTrue(repository.append(start(fixture, 2, NOW.plusSeconds(1), "start-lifecycle",
                "agent-lifecycle", "lease-lifecycle", policyLease(fixture, "lifecycle")),
                evidence(fixture, "start-lifecycle", NOW.plusSeconds(1))).accepted());
        assertEquals(AgentInstanceLifecycleState.RUNNING,
                repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                        new StableId("agent-lifecycle")).orElseThrow().state());
        assertEquals(ExecutionLeaseLifecycleState.ACTIVE,
                repository.findLease(fixture.organization, fixture.run, fixture.node,
                        new StableId("lease-lifecycle")).orElseThrow().state());

        assertTrue(repository.append(result(fixture, 3, NOW.plusSeconds(2), "result-lifecycle",
                "agent-lifecycle", "lease-lifecycle", policyLease(fixture, "lifecycle"), "SUCCEEDED"),
                evidence(fixture, "result-lifecycle", NOW.plusSeconds(2))).accepted());
        assertEquals(AgentInstanceLifecycleState.SUCCEEDED,
                repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                        new StableId("agent-lifecycle")).orElseThrow().state());
        assertEquals(ExecutionLeaseLifecycleState.RELEASED,
                repository.findLease(fixture.organization, fixture.run, fixture.node,
                        new StableId("lease-lifecycle")).orElseThrow().state());
        assertTrue(repository.findCurrentLease(fixture.organization, fixture.run, fixture.node)
                .isEmpty());
        assertEquals(3, count(database, "SELECT COUNT(*) FROM timeline_events"));
        assertEquals(3, count(database, "SELECT COUNT(*) FROM transactional_outbox"));
    }

    @Test
    void expiredLeaseIsObservedAsOrphanAndOldCallbackIsRejectedAfterRestartBoundary() {
        SqliteConnectionFactory database = database();
        Fixture fixture = seed(database, "expiry");
        RuntimeAgentLeaseRepository repository = new RuntimeAgentLeaseRepository(database);
        Instant expiry = NOW.plusSeconds(10);

        assertTrue(repository.append(route(fixture, 1, NOW, "route-expiry", "agent-expiry",
                "lease-expiry", policyLease(fixture, "expiry"), "run.node.routed", expiry),
                evidence(fixture, "route-expiry", NOW)).accepted());

        RuntimeAgentLeaseRepository.StartupObservation observation =
                repository.observeStartup(expiry);
        assertEquals(1, observation.expiredLeases());
        assertEquals(AgentInstanceLifecycleState.ORPHANED,
                repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                        new StableId("agent-expiry")).orElseThrow().state());
        assertEquals(ExecutionLeaseLifecycleState.EXPIRED,
                repository.findLease(fixture.organization, fixture.run, fixture.node,
                        new StableId("lease-expiry")).orElseThrow().state());
        assertFalse(repository.validateCallback(new RuntimeAgentLeaseRepository.Callback(
                fixture.organization, fixture.run, fixture.node, new StableId("agent-expiry"),
                new StableId("lease-expiry"), policyLease(fixture, "expiry"), expiry))
                .accepted());

        RuntimeAgentLeaseRepository.StartupObservation repeated =
                new RuntimeAgentLeaseRepository(database).observeStartup(expiry.plusSeconds(1));
        assertEquals(0, repeated.expiredLeases());
        assertEquals(2, count(database, "SELECT COUNT(*) FROM timeline_events"));
    }

    @Test
    void reassignmentRevokesOldLeaseAndRejectsOldCallbackWithoutCrossRunState() {
        SqliteConnectionFactory database = database();
        Fixture fixture = seed(database, "replacement");
        RuntimeAgentLeaseRepository repository = new RuntimeAgentLeaseRepository(database);

        assertTrue(repository.append(route(fixture, 1, NOW, "route-old", "agent-old", "lease-old",
                policyLease(fixture, "old"), "run.node.routed"), evidence(fixture, "route-old", NOW)).accepted());
        assertTrue(repository.append(route(fixture, 2, NOW.plusSeconds(1), "route-new", "agent-new",
                "lease-new", policyLease(fixture, "new"), "run.node.reassigned"),
                evidence(fixture, "route-new", NOW.plusSeconds(1))).accepted());

        assertEquals(AgentInstanceLifecycleState.ORPHANED,
                repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                        new StableId("agent-old")).orElseThrow().state());
        assertEquals(ExecutionLeaseLifecycleState.REVOKED,
                repository.findLease(fixture.organization, fixture.run, fixture.node,
                        new StableId("lease-old")).orElseThrow().state());
        assertEquals(AgentInstanceLifecycleState.CREATED,
                repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                        new StableId("agent-new")).orElseThrow().state());
        assertEquals(new StableId("lease-new"), repository.findCurrentLease(
                fixture.organization, fixture.run, fixture.node).orElseThrow().leaseId());

        var oldCallback = repository.validateCallback(new RuntimeAgentLeaseRepository.Callback(
                fixture.organization, fixture.run, fixture.node, new StableId("agent-old"),
                new StableId("lease-old"), policyLease(fixture, "old"), NOW.plusSeconds(1)));
        assertFalse(oldCallback.accepted());
        assertNotNull(oldCallback.reasonCode());
        assertTrue(repository.validateCallback(new RuntimeAgentLeaseRepository.Callback(
                fixture.organization, fixture.run, fixture.node, new StableId("agent-new"),
                new StableId("lease-new"), policyLease(fixture, "new"), NOW.plusSeconds(1)))
                .accepted());

        Fixture other = seed(database, "other");
        assertTrue(repository.findAgentInstances(other.organization, fixture.run).isEmpty());
        assertTrue(repository.findAgentInstances(fixture.organization, other.run).isEmpty());
    }

    @Test
    void crossOrganizationPolicyLeaseCannotCreateRuntimeFacts() {
        SqliteConnectionFactory database = database();
        Fixture fixture = seed(database, "scope-a");
        Fixture other = seed(database, "scope-b");
        RuntimeAgentLeaseRepository repository = new RuntimeAgentLeaseRepository(database);

        var rejected = repository.append(route(fixture, 1, NOW, "route-cross-org",
                "agent-cross-org", "lease-cross-org", policyLease(other, "old"),
                "run.node.routed"), evidence(fixture, "route-cross-org", NOW));
        assertFalse(rejected.accepted());
        assertEquals("RUNTIME_ROUTE_POLICY_LEASE_MISMATCH", rejected.reasonCode());
        assertEquals(0, count(database, "SELECT COUNT(*) FROM timeline_events"));
        assertTrue(repository.findAgentInstances(fixture.organization, fixture.run).isEmpty());
    }

    @Test
    void terminalTransitionFailureRollsBackTimelineAndFactsTogether() {
        SqliteConnectionFactory database = database();
        Fixture fixture = seed(database, "rollback");
        RuntimeAgentLeaseRepository repository = new RuntimeAgentLeaseRepository(database);
        assertTrue(repository.append(route(fixture, 1, NOW, "route-rollback", "agent-rollback",
                "lease-rollback", policyLease(fixture, "rollback"), "run.node.routed"),
                evidence(fixture, "route-rollback", NOW)).accepted());
        assertTrue(repository.append(start(fixture, 2, NOW.plusSeconds(1), "start-rollback",
                "agent-rollback", "lease-rollback", policyLease(fixture, "rollback")),
                evidence(fixture, "start-rollback", NOW.plusSeconds(1))).accepted());
        assertTrue(repository.append(result(fixture, 3, NOW.plusSeconds(2), "result-rollback",
                "agent-rollback", "lease-rollback", policyLease(fixture, "rollback"), "SUCCEEDED"),
                evidence(fixture, "result-rollback", NOW.plusSeconds(2))).accepted());

        var rejected = repository.append(start(fixture, 4, NOW.plusSeconds(3), "illegal-restart",
                "agent-rollback", "lease-rollback", policyLease(fixture, "rollback")),
                evidence(fixture, "illegal-restart", NOW.plusSeconds(3)));
        assertFalse(rejected.accepted());
        assertEquals("EXECUTION_LEASE_EXPIRED", rejected.reasonCode());
        assertEquals(3, count(database, "SELECT COUNT(*) FROM timeline_events"));
        assertEquals(AgentInstanceLifecycleState.SUCCEEDED,
                repository.findAgentInstance(fixture.organization, fixture.run, fixture.node,
                        new StableId("agent-rollback")).orElseThrow().state());
        assertEquals(ExecutionLeaseLifecycleState.RELEASED,
                repository.findLease(fixture.organization, fixture.run, fixture.node,
                        new StableId("lease-rollback")).orElseThrow().state());
    }

    @Test
    void lifecycleContractsRejectTerminalRegressionAndExpiredValidity() {
        assertFalse(AgentInstanceLifecycleState.SUCCEEDED.canTransitionTo(
                AgentInstanceLifecycleState.RUNNING));
        assertFalse(ExecutionLeaseLifecycleState.RELEASED.canTransitionTo(
                ExecutionLeaseLifecycleState.ACTIVE));
        assertTrue(ExecutionLeaseLifecycleState.ISSUED.validAt(
                NOW.plusSeconds(1), NOW, NOW.plusSeconds(2)));
        assertFalse(ExecutionLeaseLifecycleState.ISSUED.validAt(
                NOW.plusSeconds(2), NOW, NOW.plusSeconds(2)));
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("runtime-agent-lease.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        return database;
    }

    private static Fixture seed(SqliteConnectionFactory database, String suffix) {
        Fixture fixture = Fixture.of(suffix);
        SqliteTransaction.execute(database, connection -> {
            execute(connection, """
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES (?, ?, 'ACTIVE', ?, 0, ?, ?)
                    """, fixture.organization.value(), "Runtime " + suffix,
                    fixture.policy.value(), NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES (?, ?, 'file', ?, 0, 1, '[]', NULL, 'test', 0, ?, ?)
                    """, fixture.space.value(), fixture.organization.value(),
                    "temp://" + suffix, NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES (?, ?, 1, '["read"]', ?, 'DENY', ?)
                    """, fixture.policy.value(), fixture.organization.value(),
                    "[\"" + fixture.space.value() + "\"]", NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES (?, ?, ?, 'runtime test role', '[]', 0, ?, ?)
                    """, fixture.role.value(), fixture.organization.value(), "Role " + suffix,
                    NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, '', 'runtime-test', 1, 0, ?, ?)
                    """, fixture.profile.value(), fixture.organization.value(), fixture.role.value(),
                    "Profile " + suffix, NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO executor_registry(
                        executor_id, adapter_type, protocol_major, protocol_minor, status,
                        governance_level, registration_key, registration_fingerprint,
                        observed_at, registered_at, updated_at)
                    VALUES (?, 'runtime-test', 1, 0, 'AVAILABLE', 'MANAGED', ?, ?, ?, ?, ?)
                    """, fixture.executor.value(), "registration-" + suffix,
                    "fingerprint-" + suffix, NOW.toEpochMilli(), NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO executor_assignments(assignment_id, organization_id, agent_profile_id,
                                                     executor_id, priority, valid_from, valid_until,
                                                     version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 0, ?, ?, 0, ?, ?)
                    """, fixture.assignment.value(), fixture.organization.value(), fixture.profile.value(),
                    fixture.executor.value(), NOW.minusSeconds(1).toEpochMilli(),
                    NOW.plusSeconds(600).toEpochMilli(), NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                              policy_set_id, policy_version, goal,
                                              artifact_contract_json, acceptance_conditions_json, status,
                                              latest_plan_version, confirmed_plan_version, version,
                                              created_at, updated_at)
                    VALUES (?, ?, ?, ?, 1, 'runtime fact test', '{}', '[]', 'CONFIRMED', 1, 1, 0, ?, ?)
                    """, fixture.mission.value(), fixture.organization.value(), fixture.space.value(),
                    fixture.policy.value(), NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES (?, 1, 'TEMPLATE', '[]', ?)
                    """, fixture.mission.value(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES (?, ?, ?, 1, ?, 'RUNNING', ?, ?)
                    """, fixture.run.value(), fixture.organization.value(), fixture.mission.value(),
                    "run-key-" + suffix, NOW.toEpochMilli(), NOW.toEpochMilli());
            execute(connection, """
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES (?, ?, 'PENDING', ?, ?)
                    """, fixture.run.value(), fixture.node.value(), NOW.toEpochMilli(), NOW.toEpochMilli());
            for (String leaseId : List.of("old", "new", "lifecycle", "expiry", "rollback")) {
                execute(connection, """
                        INSERT INTO policy_leases(lease_id, organization_id, run_id, resource_space_id,
                                                 policy_set_id, policy_version, allowed_operations_json,
                                                 issued_at, expires_at, decision)
                        VALUES (?, ?, ?, ?, ?, 1, '["read"]', ?, ?, 'ALLOW')
                        """, "policy-lease-" + leaseId + "-" + suffix,
                        fixture.organization.value(), fixture.run.value(), fixture.space.value(),
                        fixture.policy.value(), NOW.toEpochMilli(), NOW.plusSeconds(600).toEpochMilli());
            }
            return null;
        });
        return fixture;
    }

    private static StableId policyLease(Fixture fixture, String token) {
        return new StableId("policy-lease-" + token + "-" + fixture.suffix);
    }

    private static EventEnvelope route(Fixture fixture, long sequence, Instant timestamp,
                                       String eventId, String agentId, String leaseId,
                                       StableId policyLeaseId, String kind) {
        return route(fixture, sequence, timestamp, eventId, agentId, leaseId, policyLeaseId, kind,
                timestamp.plusSeconds(60));
    }

    private static EventEnvelope route(Fixture fixture, long sequence, Instant timestamp,
                                       String eventId, String agentId, String leaseId,
                                       StableId policyLeaseId, String kind, Instant expiresAt) {
        return event(fixture, sequence, timestamp, eventId, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                agentId, new EventPayload.Data(kind, Map.of(
                        "roleId", fixture.role.value(),
                        "assignmentId", fixture.assignment.value(),
                        "assignmentLeaseId", leaseId,
                        "policyLeaseId", policyLeaseId.value(),
                        "leaseExpiresAt", Long.toString(expiresAt.toEpochMilli()))));
    }

    private static EventEnvelope start(Fixture fixture, long sequence, Instant timestamp,
                                       String eventId, String agentId, String leaseId,
                                       StableId policyLeaseId) {
        return event(fixture, sequence, timestamp, eventId, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED,
                agentId, new EventPayload.Data("run.node.started", Map.of(
                        "assignmentId", fixture.assignment.value(),
                        "assignmentLeaseId", leaseId,
                        "policyLeaseId", policyLeaseId.value(),
                        "state", "RUNNING")));
    }

    private static EventEnvelope result(Fixture fixture, long sequence, Instant timestamp,
                                        String eventId, String agentId, String leaseId,
                                        StableId policyLeaseId, String state) {
        return event(fixture, sequence, timestamp, eventId, ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT,
                agentId, new EventPayload.Data("run.node.result", Map.of(
                        "assignmentId", fixture.assignment.value(),
                        "assignmentLeaseId", leaseId,
                        "policyLeaseId", policyLeaseId.value(),
                        "state", state)));
    }

    private static EventEnvelope event(Fixture fixture, long sequence, Instant timestamp,
                                       String eventId, ControlPlaneEvent.Type type,
                                       String agentId, EventPayload payload) {
        return new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId), type, sequence, timestamp,
                "trace-runtime-agent-lease", payload, fixture.organization, fixture.executor,
                fixture.profile, new StableId(agentId), fixture.space, fixture.mission, fixture.run,
                fixture.node, fixture.policy);
    }

    private static EvidenceRecord evidence(Fixture fixture, String eventId, Instant timestamp) {
        return new EvidenceRecord(new StableId("evidence-" + eventId), fixture.organization,
                fixture.run, null, null, null, null, null, null, null, null,
                "RUNTIME_TEST", "runtime fact transition", timestamp);
    }

    private static void execute(java.sql.Connection connection, String sql, Object... values)
            throws java.sql.SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                Object value = values[index];
                if (value == null) statement.setNull(index + 1, java.sql.Types.VARCHAR);
                else if (value instanceof Long number) statement.setLong(index + 1, number);
                else statement.setString(index + 1, value.toString());
            }
            statement.executeUpdate();
        }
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

    private record Fixture(String suffix, StableId organization, StableId space, StableId policy,
                           StableId role, StableId profile, StableId executor,
                           StableId assignment, StableId mission, StableId run, StableId node) {
        private static Fixture of(String suffix) {
            return new Fixture(suffix, new StableId("org-agent-lease-" + suffix),
                    new StableId("space-agent-lease-" + suffix),
                    new StableId("policy-agent-lease-" + suffix),
                    new StableId("role-agent-lease-" + suffix),
                    new StableId("profile-agent-lease-" + suffix),
                    new StableId("executor-agent-lease-" + suffix),
                    new StableId("assignment-agent-lease-" + suffix),
                    new StableId("mission-agent-lease-" + suffix),
                    new StableId("run-agent-lease-" + suffix),
                    new StableId("node-agent-lease-" + suffix));
        }
    }
}
