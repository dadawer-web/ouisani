package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.health.ExecutorHealthState;
import com.ouisani.aios.core.controlplane.domain.health.HeartbeatWindow;
import com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLeaseLifecycleState;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutorHealthServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void heartbeatWindowsAreMonotonicAndOfflineStopsAssignment() {
        SqliteConnectionFactory database = database("health.sqlite3");
        RecordingPublisher publisher = new RecordingPublisher();
        Clock clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        StableId executorId = new StableId("executor-health-service");
        registry.register(new ExecutorRegistry.RegistrationRequest(executorId, "fake",
                new SchemaVersion(1, 0), GovernanceLevel.MANAGED, List.of(capability()), "health-register"));
        AtomicLong monotonic = new AtomicLong();
        ExecutorHealthService service = new ExecutorHealthService(registry,
                new ExecutorHealthRepository(database), new IncidentRepository(database),
                new RuntimeAgentLeaseRepository(database), publisher, clock,
                new HeartbeatWindow(Duration.ofSeconds(30), Duration.ofSeconds(90)),
                monotonic::get, "test-process");

        ExecutorHealthService.HeartbeatResult first = service.heartbeat(
                new ExecutorHealthService.HeartbeatRequest(executorId, 0L,
                        Instant.ofEpochMilli(1_000), "test-process", ExecutorStatus.AVAILABLE,
                        "heartbeat_ok"));
        assertEquals(ExecutorHealthService.Outcome.CREATED, first.outcome());
        assertEquals(ExecutorHealthState.HEALTHY, first.fact().state());
        assertTrue(registry.isAssignable(executorId));

        ExecutorHealthService.HeartbeatResult duplicate = service.heartbeat(
                new ExecutorHealthService.HeartbeatRequest(executorId, 0L,
                        Instant.ofEpochMilli(1_001), "test-process", ExecutorStatus.AVAILABLE,
                        "heartbeat_duplicate"));
        assertEquals(ExecutorHealthService.Outcome.STALE, duplicate.outcome());
        assertEquals(1, service.findAll().size());

        ExecutorHealthService.EvaluationResult suspect = service.evaluateMissing(
                Duration.ofSeconds(30).toNanos(), Instant.ofEpochMilli(31_000), "test-process");
        assertEquals(1, suspect.transitionCount());
        assertEquals(ExecutorHealthState.SUSPECT,
                service.find(executorId).orElseThrow().state());
        assertEquals(ExecutorStatus.DEGRADED,
                registry.find(executorId).orElseThrow().registration().status());
        assertEquals(1, new IncidentRepository(database).findAll(null).size());

        assertEquals(0, service.evaluateMissing(Duration.ofSeconds(30).toNanos(),
                Instant.ofEpochMilli(31_001), "test-process").transitionCount(),
                "same boundary must not create a second transition");

        ExecutorHealthService.EvaluationResult offline = service.evaluateMissing(
                Duration.ofSeconds(90).toNanos(), Instant.ofEpochMilli(91_000), "test-process");
        assertEquals(1, offline.transitionCount());
        assertEquals(ExecutorHealthState.OFFLINE,
                service.find(executorId).orElseThrow().state());
        assertEquals(ExecutorStatus.OFFLINE,
                registry.find(executorId).orElseThrow().registration().status());
        assertFalse(registry.isAssignable(executorId));
        assertEquals(1, new IncidentRepository(database).findAll(null).size(),
                "suspect/offline alerts share one incident key");
        assertEquals(0, offline.transitions().getFirst().offlineImpact().affectedCount());
        assertEquals(0, service.evaluateMissing(Duration.ofSeconds(91).toNanos(),
                Instant.ofEpochMilli(92_000), "test-process").transitionCount());

        // A fresh heartbeat can make the Executor healthy again, but it does
        // not resolve the durable incident or resurrect an old lease.
        ExecutorHealthService.HeartbeatResult recovered = service.heartbeat(
                new ExecutorHealthService.HeartbeatRequest(executorId, 1L,
                        Instant.ofEpochMilli(92_000), "new-process", ExecutorStatus.AVAILABLE,
                        "heartbeat_recovered"));
        assertEquals(ExecutorHealthService.Outcome.UPDATED, recovered.outcome());
        assertEquals(ExecutorHealthState.HEALTHY,
                service.find(executorId).orElseThrow().state());
        assertEquals(ExecutorStatus.AVAILABLE,
                registry.find(executorId).orElseThrow().registration().status());
        assertEquals("OPEN", new IncidentRepository(database).findAll(null).getFirst()
                .status().name(), "recovery does not silently resolve the incident");
    }

    @Test
    void restartUsesWallClockOnlyToDetectMissingHeartbeat() {
        SqliteConnectionFactory database = database("restart-health.sqlite3");
        RecordingPublisher publisher = new RecordingPublisher();
        StableId executorId = new StableId("executor-restart-health");
        Clock firstClock = Clock.fixed(Instant.ofEpochMilli(10_000), ZoneOffset.UTC);
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, firstClock);
        registry.register(new ExecutorRegistry.RegistrationRequest(executorId, "fake",
                new SchemaVersion(1, 0), GovernanceLevel.MANAGED, List.of(capability()), "restart-register"));
        ExecutorHealthRepository facts = new ExecutorHealthRepository(database);
        IncidentRepository incidents = new IncidentRepository(database);
        ExecutorHealthService first = new ExecutorHealthService(registry, facts, incidents,
                new RuntimeAgentLeaseRepository(database), publisher, firstClock,
                new HeartbeatWindow(Duration.ofSeconds(30), Duration.ofSeconds(90)),
                () -> 100L, "old-process");
        first.heartbeat(new ExecutorHealthService.HeartbeatRequest(executorId, 100L,
                Instant.ofEpochMilli(10_000), "old-process", ExecutorStatus.AVAILABLE, "ok"));

        ExecutorHealthService restarted = new ExecutorHealthService(registry, facts, incidents,
                new RuntimeAgentLeaseRepository(database), publisher,
                Clock.fixed(Instant.ofEpochMilli(100_000), ZoneOffset.UTC),
                new HeartbeatWindow(Duration.ofSeconds(30), Duration.ofSeconds(90)),
                () -> 20L, "new-process");
        ExecutorHealthService.EvaluationResult result = restarted.evaluateMissing(
                20L, Instant.ofEpochMilli(100_000), "new-process");
        assertEquals(1, result.transitionCount());
        assertEquals("WALL_CLOCK_AFTER_RESTART",
                result.transitions().getFirst().elapsedBasis());
        assertEquals(ExecutorHealthState.OFFLINE, facts.find(executorId).orElseThrow().state());
        assertEquals(ExecutorStatus.OFFLINE,
                registry.find(executorId).orElseThrow().registration().status());
    }

    @Test
    void offlineExecutorInvalidatesActiveLeaseAndPausesItsRun() throws Exception {
        SqliteConnectionFactory database = database("offline-runtime.sqlite3");
        RecordingPublisher publisher = new RecordingPublisher();
        Clock clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);
        StableId executorId = new StableId("executor-offline-runtime");
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        registry.register(new ExecutorRegistry.RegistrationRequest(executorId, "fake",
                new SchemaVersion(1, 0), GovernanceLevel.MANAGED, List.of(capability()), "runtime-register"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(executorId, 1_001,
                ExecutorStatus.AVAILABLE, "ready"));
        installActiveRuntimeFacts(database, executorId);

        RuntimeAgentLeaseRepository runtime = new RuntimeAgentLeaseRepository(database);
        IncidentRepository incidents = new IncidentRepository(database);
        ExecutorHealthService service = new ExecutorHealthService(registry,
                new ExecutorHealthRepository(database), incidents, runtime, publisher, clock,
                new HeartbeatWindow(Duration.ofSeconds(30), Duration.ofSeconds(90)),
                () -> 1L, "runtime-test");
        service.heartbeat(new ExecutorHealthService.HeartbeatRequest(executorId, 1L,
                Instant.ofEpochMilli(1_001), "runtime-test", ExecutorStatus.AVAILABLE, "ready"));
        service.evaluateMissing(Duration.ofSeconds(30).toNanos(), Instant.ofEpochMilli(31_000),
                "runtime-test");
        ExecutorHealthService.EvaluationResult offline = service.evaluateMissing(
                Duration.ofSeconds(90).toNanos() + 1L, Instant.ofEpochMilli(2_000), "runtime-test");
        RuntimeAgentLeaseRepository.OfflineImpact impact = offline.transitions().getFirst()
                .offlineImpact();
        assertEquals(1, impact.affectedCount());
        StableId organization = new StableId("org-runtime-offline");
        StableId run = new StableId("run-runtime-offline");
        StableId node = new StableId("node-runtime-offline");
        StableId agent = new StableId("agent-runtime-offline");
        StableId lease = new StableId("lease-runtime-offline");
        assertEquals(ExecutionLeaseLifecycleState.IN_DOUBT,
                runtime.findLease(organization, run, node, lease).orElseThrow().state());
        assertEquals(AgentInstanceLifecycleState.INTERRUPTED,
                runtime.findAgentInstance(organization, run, node, agent).orElseThrow().state());
        assertEquals("PAUSED", new RuntimeStateRepository(database).findRun(organization, run)
                .orElseThrow().state().name());
        assertEquals("INTERRUPTED", new RuntimeStateRepository(database).findNode(organization, run, node)
                .orElseThrow().state().name());
        assertTrue(impact.affected().getFirst().evidenceRef() != null);
        assertTrue(incidents.findAll(organization).stream()
                .anyMatch(incident -> !incident.evidenceRefs().isEmpty()),
                "the node Incident must point to the durable offline observation");
        assertFalse(registry.isAssignable(executorId));
        assertFalse(runtime.validateCallback(new RuntimeAgentLeaseRepository.Callback(organization,
                run, node, agent, lease, new StableId("policy-lease-runtime-offline"),
                Instant.ofEpochMilli(2_001))).accepted());
    }

    private static void installActiveRuntimeFacts(SqliteConnectionFactory database,
                                                    StableId executorId) throws Exception {
        try (Connection connection = database.open()) {
            connection.setAutoCommit(false);
            execute(connection, "INSERT INTO organizations(organization_id,name,status,policy_set_id,version,created_at,updated_at) VALUES ('org-runtime-offline','Runtime Org','ACTIVE',NULL,0,1000,1000)");
            execute(connection, "INSERT INTO role_definitions(role_id,organization_id,name,description,capability_requirements_json,version,created_at,updated_at) VALUES ('role-runtime-offline','org-runtime-offline','Worker','worker','[]',0,1000,1000)");
            execute(connection, "INSERT INTO agent_profiles(agent_profile_id,organization_id,role_id,display_name,instructions,memory_scope,active,version,created_at,updated_at) VALUES ('profile-runtime-offline','org-runtime-offline','role-runtime-offline','Profile','', 'run',1,0,1000,1000)");
            execute(connection, "INSERT INTO executor_assignments(assignment_id,organization_id,agent_profile_id,executor_id,priority,valid_from,valid_until,version,created_at,updated_at) VALUES ('assignment-runtime-offline','org-runtime-offline','profile-runtime-offline','" + executorId.value() + "',0,1000,100000,0,1000,1000)");
            execute(connection, "INSERT INTO resource_spaces(resource_space_id,organization_id,connector_type,root_locator,read_only,write_allowed,prohibited_ranges_json,secret_ref,retention_policy,version,created_at,updated_at) VALUES ('space-runtime-offline','org-runtime-offline','file','runtime-root',0,1,'[]',NULL,'test',0,1000,1000)");
            execute(connection, "INSERT INTO policy_sets(policy_set_id,organization_id,policy_version,allowed_operations_json,resource_space_ids_json,default_decision,created_at) VALUES ('policy-runtime-offline','org-runtime-offline',1,'[\"read\"]','[\"space-runtime-offline\"]','DENY',1000)");
            execute(connection, "INSERT INTO mission_specs(mission_id,organization_id,resource_space_id,policy_set_id,policy_version,goal,artifact_contract_json,acceptance_conditions_json,status,latest_plan_version,confirmed_plan_version,version,created_at,updated_at) VALUES ('mission-runtime-offline','org-runtime-offline','space-runtime-offline','policy-runtime-offline',1,'offline test','[]','[]','CONFIRMED',1,1,0,1000,1000)");
            execute(connection, "INSERT INTO plan_versions(mission_id,plan_version,source,nodes_json,created_at) VALUES ('mission-runtime-offline',1,'TEMPLATE','[{\"nodeId\":\"node-runtime-offline\",\"kind\":\"test\",\"description\":\"test\",\"dependencies\":[]}]',1000)");
            execute(connection, "INSERT INTO control_plane_runs(run_id,organization_id,mission_id,plan_version,idempotency_key,status,submitted_at,updated_at) VALUES ('run-runtime-offline','org-runtime-offline','mission-runtime-offline',1,'runtime-start','RUNNING',1000,1000)");
            execute(connection, "INSERT INTO run_nodes(run_id,node_id,status,created_at,updated_at) VALUES ('run-runtime-offline','node-runtime-offline','PENDING',1000,1000)");
            execute(connection, "INSERT INTO policy_leases(lease_id,organization_id,run_id,resource_space_id,policy_set_id,policy_version,allowed_operations_json,issued_at,expires_at,decision) VALUES ('policy-lease-runtime-offline','org-runtime-offline','run-runtime-offline','space-runtime-offline','policy-runtime-offline',1,'[\"read\"]',1000,100000,'ALLOW')");
            execute(connection, "INSERT INTO runtime_agent_instance_state_facts(agent_instance_id,organization_id,run_id,node_id,agent_profile_id,role_id,executor_id,parent_agent_instance_id,status,version,last_event_sequence,reason_code,identity_gap_code,created_at,updated_at) VALUES ('agent-runtime-offline','org-runtime-offline','run-runtime-offline','node-runtime-offline','profile-runtime-offline','role-runtime-offline','" + executorId.value() + "',NULL,'RUNNING',0,0,NULL,NULL,1000,1000)");
            execute(connection, "INSERT INTO runtime_execution_lease_facts(lease_id,organization_id,run_id,node_id,agent_instance_id,assignment_id,policy_lease_id,status,issued_at,expires_at,revoked_at,version,last_event_sequence,reason_code,created_at,updated_at) VALUES ('lease-runtime-offline','org-runtime-offline','run-runtime-offline','node-runtime-offline','agent-runtime-offline','assignment-runtime-offline','policy-lease-runtime-offline','ACTIVE',1000,100000,NULL,0,0,NULL,1000,1000)");
            connection.commit();
        }
    }

    private static void execute(Connection connection, String sql) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

    private SqliteConnectionFactory database(String name) {
        return new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(tempDir.resolve(name)));
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(new StableId("health-capability"), "health",
                new SchemaVersion(1, 0), Set.of("health"), GovernanceLevel.MANAGED);
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public synchronized PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
