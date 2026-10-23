package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RunApplicationServiceTest {

    private static final StableId ORG = new StableId("org-p1-run");
    private static final StableId ROLE = new StableId("role-p1-run");
    private static final StableId PROFILE = new StableId("profile-p1-run");
    private static final StableId EXECUTOR_A = new StableId("executor-a-p1-run");
    private static final StableId EXECUTOR_B = new StableId("executor-b-p1-run");
    private static final StableId CAPABILITY = new StableId("cap-p1-run");
    private static final StableId SPACE = new StableId("space-p1-run");
    private static final StableId POLICY = new StableId("policy-p1-run");
    private static final StableId BINDING = new StableId("binding-p1-run");
    private static final StableId MISSION = new StableId("mission-p1-run");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void pauseStopsNewLeasesAndDoesNotChangeAnotherRun() throws Exception {
        Fixture fixture = fixture();
        RunApplicationService service = fixture.service(new InMemoryRunControlJournal());
        service.registerRun(fixture.registration(fixture.runA));
        service.registerRun(fixture.registration(fixture.runB));

        ExecutorRouter.RouteResult routedA = route(fixture, fixture.runA, "pause-node");
        ExecutorRouter.RouteResult routedB = route(fixture, fixture.runB, "other-node");
        service.route(routedA.decision().request());
        service.route(routedB.decision().request());
        RunApplicationService.NodeIdentity identityA = identity(routedA);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                service.markStarted(identityA).outcome());

        RunApplicationService.CommandResult paused = service.pause(new RunApplicationService.PauseCommand(
                ORG, fixture.runA, new StableId("pause-command"), "operator pause", NOW,
                Duration.ofSeconds(2)));
        assertEquals(RunApplicationService.Outcome.ACCEPTED, paused.outcome());
        assertEquals(RunApplicationService.RunControlStatus.PAUSED,
                paused.snapshot().status());
        assertEquals(RunApplicationService.Outcome.IDEMPOTENT,
                service.pause(new RunApplicationService.PauseCommand(
                        ORG, fixture.runA, new StableId("pause-command"), "operator pause", NOW,
                        Duration.ofSeconds(2))).outcome());

        ExecutorRouter.RouteRequest blockedRequest = request(fixture, fixture.runA, "new-after-pause",
                "route-after-pause", "instance-after-pause", "lease-after-pause", "policy-after-pause");
        assertEquals(RunApplicationService.Outcome.REJECTED,
                service.route(blockedRequest).outcome());
        assertEquals("RUN_NOT_ACCEPTING_LEASE", service.route(blockedRequest).reasonCode());
        assertEquals(RunApplicationService.RunControlStatus.RUNNING,
                service.snapshot(ORG, fixture.runB).orElseThrow().status());
        assertEquals(1, fixture.adapterA.pauseCalls);
    }

    @Test
    void cancelTimeoutIsRecordedAndRepeatedCancelCannotRegressOrPretendConfirmed() throws Exception {
        Fixture fixture = fixture();
        fixture.adapterA.cancelConfirmed = false;
        InMemoryRunControlJournal journal = new InMemoryRunControlJournal();
        RunApplicationService service = fixture.service(journal);
        service.registerRun(fixture.registration(fixture.runA));
        ExecutorRouter.RouteResult routed = route(fixture, fixture.runA, "cancel-node");
        service.route(routed.decision().request());
        service.markStarted(identity(routed));

        RunApplicationService.CancelCommand command = new RunApplicationService.CancelCommand(
                ORG, fixture.runA, new StableId("cancel-command"), "operator cancel", NOW,
                Duration.ofMillis(1));
        RunApplicationService.CommandResult result = service.cancel(command);
        assertEquals(RunApplicationService.Outcome.ACCEPTED, result.outcome());
        assertEquals(RunApplicationService.RunControlStatus.INTERRUPTED,
                result.snapshot().status());
        assertEquals("CANCEL_CONFIRMATION_TIMEOUT", result.reasonCode());
        assertEquals(RunApplicationService.Outcome.IDEMPOTENT, service.cancel(command).outcome());
        assertEquals(RunApplicationService.Outcome.REJECTED,
                service.validateCallback(callbackRequest(routed)).outcome());
        assertTrue(journal.events(ORG, fixture.runA).stream().anyMatch(event ->
                event.payload().fields().containsValue("TIMEOUT")));
    }

    @Test
    void manualReassignRechecksRouterAndRejectsOldCallbackAndApproval() throws Exception {
        Fixture fixture = fixture();
        InMemoryRunControlJournal journal = new InMemoryRunControlJournal();
        RunApplicationService service = fixture.service(journal);
        service.registerRun(fixture.registration(fixture.runA));
        ExecutorRouter.RouteResult oldRoute = route(fixture, fixture.runA, "reassign-node");
        service.route(oldRoute.decision().request());
        RunApplicationService.NodeIdentity oldIdentity = identity(oldRoute);
        service.bindAction(new RunApplicationService.ActionBinding(ORG, fixture.runA,
                oldRoute.decision().request().nodeId(), oldIdentity, "sha256:old-action"));

        ExecutorRouter.RouteRequest replacement = request(fixture, fixture.runA, "reassign-node",
                "route-reassign", "instance-reassign", "lease-reassign", "policy-reassign");
        RunApplicationService.RouteControlResult reassigned = service.manualReassign(
                new RunApplicationService.ManualReassignCommand(replacement, EXECUTOR_B));
        assertEquals(RunApplicationService.Outcome.ACCEPTED, reassigned.outcome());
        assertEquals(EXECUTOR_B, reassigned.decision().registration().executorId());

        assertEquals(RunApplicationService.Outcome.REJECTED,
                service.validateCallback(callbackRequest(oldRoute)).outcome());
        assertEquals("APPROVAL_OLD_ASSIGNMENT", service.validateApproval(
                new RunApplicationService.ApprovalCheckRequest(ORG, fixture.runA,
                        oldRoute.decision().request().nodeId(), oldIdentity, "sha256:old-action", NOW)).reasonCode());
        RunApplicationService.NodeIdentity replacementIdentity = identity(reassigned.decision());
        assertEquals(RunApplicationService.Outcome.ACCEPTED, service.validateCallback(
                new RunApplicationService.CallbackCheckRequest(ORG, fixture.runA,
                        replacement.nodeId(), replacementIdentity.agentInstanceId(),
                        replacementIdentity.assignmentLeaseId(), replacementIdentity.policyLeaseId(), NOW)).outcome());
        assertEquals(0, fixture.adapterA.cancelCalls,
                "not-started manual reassignment revokes the old lease without rerunning the adapter");
    }

    @Test
    void inDoubtNodeCannotBeReassignedAndRunStateIsNotBorrowedBySecondRun() throws Exception {
        Fixture fixture = fixture();
        RunApplicationService service = fixture.service(new InMemoryRunControlJournal());
        service.registerRun(fixture.registration(fixture.runA));
        service.registerRun(fixture.registration(fixture.runB));
        ExecutorRouter.RouteResult oldRoute = route(fixture, fixture.runA, "in-doubt-node");
        service.route(oldRoute.decision().request());
        RunApplicationService.CommandResult inDoubt = service.recordOutcome(
                new RunApplicationService.NodeOutcomeCommand(ORG, fixture.runA,
                        oldRoute.decision().request().nodeId(), identity(oldRoute),
                        RunApplicationService.NodeOutcome.IN_DOUBT, "SIDE_EFFECT_STATUS_UNKNOWN",
                        null, NOW));
        assertEquals(RunApplicationService.RunControlStatus.IN_DOUBT,
                inDoubt.snapshot().status());
        RunApplicationService.RouteControlResult rejected = service.manualReassign(
                new RunApplicationService.ManualReassignCommand(
                        request(fixture, fixture.runA, "in-doubt-node", "route-in-doubt-retry",
                                "instance-in-doubt-retry", "lease-in-doubt-retry", "policy-in-doubt-retry"),
                        EXECUTOR_B));
        assertEquals("IN_DOUBT_NOT_RESTARTABLE", rejected.reasonCode());

        ExecutorRouter.RouteRequest otherRequest = request(fixture, fixture.runB, "same-node-name",
                "route-same-node-name", "instance-same-node-name", "lease-same-node-name",
                "policy-same-node-name");
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                service.route(otherRequest).outcome());
        assertEquals(RunApplicationService.RunControlStatus.RUNNING,
                service.snapshot(ORG, fixture.runB).orElseThrow().status());
        assertEquals(0, fixture.adapterB.cancelCalls);
    }

    @Test
    void sqliteJournalCommitsTimelineAndExplicitEvidenceGapTogether() throws Exception {
        Fixture fixture = fixture();
        SqliteConnectionFactory database = fixture.database;
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        RunApplicationService service = fixture.service(journal);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                service.registerRun(fixture.registration(fixture.runA)).outcome());
        assertEquals(2, journal.events(ORG, fixture.runA).size());
        assertEquals(2, journal.events(ORG, fixture.runA).get(1).sequence());
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM timeline_events WHERE run_id=?")) {
            statement.setString(1, fixture.runA.value());
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1), "RUN_STARTED plus control event");
            }
        }
        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT status, gap_code, summary FROM evidence_records WHERE run_id=?")) {
            statement.setString(1, fixture.runA.value());
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("EVIDENCE_GAP", rows.getString("status"));
                assertEquals("CONTROL_EVENT_SOURCE_UNLINKED", rows.getString("gap_code"));
                assertFalse(rows.getString("summary").contains("secret"));
            }
        }
    }

    @Test
    void nodeOutcomeWritesCheckpointWithTheControlEventTransaction() throws Exception {
        Fixture fixture = fixture();
        SqliteRunControlJournal journal = new SqliteRunControlJournal(fixture.database);
        RunApplicationService service = fixture.service(journal);
        service.registerRun(fixture.registration(fixture.runA));
        ExecutorRouter.RouteResult routed = fixture.router.route(request(fixture, fixture.runA,
                "pause-node", "route-pause-node", "instance-pause-node", "lease-pause-node",
                "policy-pause-node", "filesystem.read"));
        assertEquals(RunApplicationService.Outcome.IDEMPOTENT,
                service.route(routed.decision().request()).outcome());

        assertEquals(RunApplicationService.Outcome.ACCEPTED, service.recordOutcome(
                new RunApplicationService.NodeOutcomeCommand(ORG, fixture.runA,
                        new StableId("pause-node"), identity(routed),
                        RunApplicationService.NodeOutcome.SUCCEEDED,
                        "READ_RESULT_RECORDED", null, NOW)).outcome());

        RunCheckpoint checkpoint = new RunCheckpointRepository(fixture.database)
                .findLatest(ORG, fixture.runA).orElseThrow();
        assertEquals("SUCCEEDED", checkpoint.nodeState());
        assertEquals(RunCheckpoint.Replayability.READ_ONLY_REUSABLE,
                checkpoint.replayability());
        assertTrue(checkpoint.checksumMatches());
        assertTrue(journal.events(ORG, fixture.runA).stream()
                .anyMatch(event -> event.payload().kind().equals("run.node.result")));
    }

    @Test
    void allTerminalNodeOutcomesAdvanceTheRunAndPersistCompletion() throws Exception {
        Fixture fixture = fixture();
        SqliteRunControlJournal journal = new SqliteRunControlJournal(fixture.database);
        RunApplicationService service = fixture.service(journal);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                service.registerRun(fixture.registration(fixture.runA)).outcome());

        List<String> nodeNames = List.of("pause-node", "other-node", "cancel-node",
                "reassign-node", "in-doubt-node", "same-node-name", "new-after-pause");
        for (String nodeName : nodeNames) {
            RunApplicationService.RouteControlResult routed = service.route(request(fixture,
                    fixture.runA, nodeName, "terminal-route-" + nodeName,
                    "terminal-instance-" + nodeName, "terminal-lease-" + nodeName,
                    "terminal-policy-" + nodeName));
            assertEquals(RunApplicationService.Outcome.ACCEPTED, routed.outcome(),
                    routed.reasonCode() + ":" + routed.message());
            RunApplicationService.NodeIdentity identity = identity(routed.decision());
            assertEquals(RunApplicationService.Outcome.ACCEPTED, service.markStarted(identity).outcome());
            assertEquals(RunApplicationService.Outcome.ACCEPTED, service.recordOutcome(new RunApplicationService.NodeOutcomeCommand(
                    ORG, fixture.runA, new StableId(nodeName), identity,
                    RunApplicationService.NodeOutcome.SUCCEEDED, "TEST_NODE_COMPLETE", null, NOW)).outcome());
        }

        RunApplicationService.RunSnapshot snapshot = service.snapshot(ORG, fixture.runA).orElseThrow();
        assertEquals(RunApplicationService.RunControlStatus.SUCCEEDED, snapshot.status());
        assertEquals("SUCCEEDED", journal.currentStatus(ORG, fixture.runA).orElseThrow());
        assertTrue(journal.events(ORG, fixture.runA).stream()
                .anyMatch(event -> event.type() == ControlPlaneEvent.Type.RUN_COMPLETED));
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("run-control-p1.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        register(registry, EXECUTOR_A, "register-run-a", 0);
        register(registry, EXECUTOR_B, "register-run-b", 1);
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Run Control Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Worker", "run worker",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Profile", "instructions",
                "memory:run", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-run-a"), ORG,
                PROFILE, EXECUTOR_A, 0, NOW.minusSeconds(1), NOW.plusSeconds(600)));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-run-b"), ORG,
                PROFILE, EXECUTOR_B, 1, NOW.minusSeconds(1), NOW.plusSeconds(600)));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path root = tempDir.resolve("run-space");
        Files.createDirectories(root);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read", "filesystem.read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), PROFILE, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, new PolicySetRef(POLICY, 1),
                "run control mission", List.of(), List.of("accepted")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE, List.of(
                new PlanNode(new StableId("pause-node"), "inspect", "pause", List.of()),
                new PlanNode(new StableId("other-node"), "inspect", "other", List.of()),
                new PlanNode(new StableId("cancel-node"), "inspect", "cancel", List.of()),
                new PlanNode(new StableId("reassign-node"), "inspect", "reassign", List.of()),
                new PlanNode(new StableId("in-doubt-node"), "inspect", "in doubt", List.of()),
                new PlanNode(new StableId("same-node-name"), "inspect", "same name", List.of()),
                new PlanNode(new StableId("new-after-pause"), "inspect", "new", List.of()))));
        missions.confirmPlan(MISSION, 1);
        StableId runA = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "run-control-a")).value().runId();
        StableId runB = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "run-control-b")).value().runId();
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions, resources,
                publisher, fixedClock());
        return new Fixture(database, router, publisher, runA, runB,
                new ControllableAdapter(EXECUTOR_A, true, true),
                new ControllableAdapter(EXECUTOR_B, true, true));
    }

    private void register(ExecutorRegistry registry, StableId id, String key, int priority) {
        registry.register(new ExecutorRegistry.RegistrationRequest(id, "adapter-run-" + priority,
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()), key));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(id, 100 + priority,
                ExecutorStatus.AVAILABLE, "ready"));
    }

    private ExecutorRouter.RouteResult route(Fixture fixture, StableId runId, String node) {
        ExecutorRouter.RouteRequest request = request(fixture, runId, node,
                "route-" + node, "instance-" + node, "lease-" + node, "policy-" + node);
        return fixture.router.route(request);
    }

    private ExecutorRouter.RouteRequest request(Fixture fixture, StableId runId, String node,
                                                String routeKey, String instance, String lease,
                                                String policyLease) {
        return request(fixture, runId, node, routeKey, instance, lease, policyLease, "read");
    }

    private ExecutorRouter.RouteRequest request(Fixture fixture, StableId runId, String node,
                                                String routeKey, String instance, String lease,
                                                String policyLease, String resourceOperation) {
        return new ExecutorRouter.RouteRequest(new StableId(routeKey), ORG, MISSION, runId,
                new StableId(node), PROFILE, new StableId(instance), new StableId(lease),
                new StableId(policyLease), BINDING, SPACE, new PolicySetRef(POLICY, 1), resourceOperation,
                SchemaVersion.V1_0, List.of(requirement()), Duration.ofMinutes(1),
                "trace-" + node + "-" + runId.value(), NOW);
    }

    private static RunApplicationService.NodeIdentity identity(ExecutorRouter.RouteResult result) {
        return identity(result.decision());
    }

    private static RunApplicationService.NodeIdentity identity(ExecutorRouter.RouteDecision decision) {
        return new RunApplicationService.NodeIdentity(ORG, decision.request().runId(),
                decision.request().nodeId(), decision.instance().agentInstanceId(),
                decision.assignmentLease().leaseId(), decision.policyLease().leaseId());
    }

    private static RunApplicationService.CallbackCheckRequest callbackRequest(
            ExecutorRouter.RouteResult result) {
        RunApplicationService.NodeIdentity identity = identity(result);
        return new RunApplicationService.CallbackCheckRequest(ORG, result.decision().request().runId(),
                result.decision().request().nodeId(), identity.agentInstanceId(), identity.assignmentLeaseId(),
                identity.policyLeaseId(), NOW);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "inspection", SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static CapabilityRequirement requirement() {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, ExecutorRouter router,
                           RecordingPublisher publisher, StableId runA, StableId runB,
                           ControllableAdapter adapterA, ControllableAdapter adapterB) {
        RunApplicationService service(RunControlJournal journal) {
            Map<StableId, AgentAdapter> adapters = Map.of(
                    EXECUTOR_A, adapterA, EXECUTOR_B, adapterB);
            return new RunApplicationService(router, id -> Optional.ofNullable(adapters.get(id)),
                    journal, publisher, fixedClock());
        }

        RunApplicationService.RunRegistration registration(StableId runId) {
            return new RunApplicationService.RunRegistration(ORG, MISSION, runId, SPACE,
                    POLICY, "trace-registration-" + runId.value(), NOW,
                    List.of(new StableId("pause-node"), new StableId("other-node"),
                            new StableId("cancel-node"), new StableId("reassign-node"),
                            new StableId("in-doubt-node"), new StableId("same-node-name"),
                            new StableId("new-after-pause")));
        }
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }

    private static final class ControllableAdapter implements AgentAdapter {
        private final StableId executorId;
        private final AdapterDescription description;
        private boolean pauseSafe;
        private boolean cancelConfirmed;
        private int pauseCalls;
        private int cancelCalls;

        private ControllableAdapter(StableId executorId, boolean pauseSafe, boolean cancelConfirmed) {
            this.executorId = executorId;
            this.pauseSafe = pauseSafe;
            this.cancelConfirmed = cancelConfirmed;
            CapabilityDescriptor capability = new CapabilityDescriptor(CAPABILITY, "inspection",
                    SchemaVersion.V1_0, Set.of("read"), GovernanceLevel.MANAGED);
            description = new AdapterDescription(executorId, "controllable-test-adapter",
                    SchemaVersion.V1_0, List.of(capability),
                    EnumSet.of(CapabilityFlag.EVENTS, CapabilityFlag.CANCEL, CapabilityFlag.SAFE_POINT),
                    new AdapterLimits(4, 32, 120_000), GovernanceLevel.MANAGED);
        }

        @Override
        public AdapterDescription describe() {
            return description;
        }

        @Override
        public AdapterHealth health(Instant observedAt) {
            return new AdapterHealth(HealthState.AVAILABLE, 0, observedAt, "test");
        }

        @Override
        public StartResult start(StartRequest request) {
            return new StartResult(OperationStatus.ACCEPTED, request.runId(),
                    AdapterRunState.RUNNING, null);
        }

        @Override
        public List<AdapterEvent> events(EventCursor cursor) {
            return List.of();
        }

        @Override
        public CancelResult cancel(CancelRequest request) {
            cancelCalls++;
            return new CancelResult(cancelConfirmed ? OperationStatus.CONFIRMED
                    : OperationStatus.ACCEPTED, request.runId(), cancelConfirmed,
                    cancelConfirmed ? null : new StructuredError("CANCEL_TIMEOUT",
                    "cancel confirmation was not received", true, Map.of()));
        }

        @Override
        public PauseResult pause(PauseRequest request) {
            pauseCalls++;
            return new PauseResult(pauseSafe ? OperationStatus.CONFIRMED : OperationStatus.REJECTED,
                    request.runId(), pauseSafe, pauseSafe ? null : new StructuredError(
                    "SAFE_POINT_UNSUPPORTED", "test adapter did not reach safe point", false, Map.of()));
        }

        @Override
        public OperationResult checkpoint(CheckpointRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(),
                    request.checkpointId(), new StructuredError("UNSUPPORTED", "not in scope", false, Map.of()));
        }

        @Override
        public OperationResult resume(ResumeRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(),
                    request.checkpointId(), new StructuredError("UNSUPPORTED", "not in scope", false, Map.of()));
        }

        @Override
        public AdapterResult result(StableId runId) {
            return new AdapterResult(runId, ResultStatus.RUNNING, "test", List.of(), List.of(), null);
        }
    }
}
