package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.mission.CanonicalRunManifest;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunNode;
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
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalWorkflowApplicationServiceTest {

    private static final StableId ORG = new StableId("org-canonical-p1-09");
    private static final StableId ROLE = new StableId("role-canonical-p1-09");
    private static final StableId PROFILE = new StableId("profile-canonical-p1-09");
    private static final StableId EXECUTOR_A = new StableId("executor-canonical-a");
    private static final StableId CAPABILITY = new StableId("cap-canonical-p1-09");
    private static final StableId SPACE = new StableId("space-canonical-p1-09");
    private static final StableId POLICY = new StableId("policy-canonical-p1-09");
    private static final StableId BINDING = new StableId("binding-canonical-p1-09");
    private static final StableId MISSION = new StableId("mission-canonical-p1-09");
    private static final StableId RUN = new StableId("run-canonical-p1-09");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void canonicalManifestRoutesEveryNodeBeforeWorkflowEngineReceivesItAndIsIdempotent()
            throws Exception {
        Fixture fixture = fixture();
        RecordingWorkflowEngine engine = new RecordingWorkflowEngine();
        CanonicalWorkflowApplicationService service = new CanonicalWorkflowApplicationService(
                fixture.router, engine, fixedClock());

        CanonicalRunManifest manifest = manifest(fixture.runId, List.of(
                new RunNode(new StableId("node-canonical-a"), ROLE, "inspect", "first node",
                        List.of(), List.of(requirement()), "read"),
                new RunNode(new StableId("node-canonical-b"), ROLE, "inspect", "second node",
                        List.of(new StableId("node-canonical-a")), List.of(requirement()), "read")));

        CanonicalWorkflowApplicationService.LaunchResult started = service.launch(manifest);
        assertEquals(CanonicalWorkflowApplicationService.Status.STARTED, started.status());
        assertEquals(2, started.decisions().size());
        assertEquals(1, engine.calls);
        assertEquals(manifest, engine.manifest);
        assertEquals(started.decisions(), engine.decisions);

        CanonicalWorkflowApplicationService.LaunchResult repeated = service.launch(manifest);
        assertEquals(CanonicalWorkflowApplicationService.Status.IDEMPOTENT, repeated.status());
        assertEquals(1, engine.calls, "idempotent launch must not execute the engine twice");
    }

    @Test
    void blockedNodeNeverReachesWorkflowEngineOrGlobalFallback() throws Exception {
        Fixture fixture = fixture();
        RecordingWorkflowEngine engine = new RecordingWorkflowEngine();
        CanonicalWorkflowApplicationService service = new CanonicalWorkflowApplicationService(
                fixture.router, engine, fixedClock());
        CapabilityRequirement missing = new CapabilityRequirement(new StableId("cap-missing"),
                SchemaVersion.V1_0, Set.of("read"), GovernanceLevel.MANAGED);
        CanonicalRunManifest manifest = manifest(fixture.runId, List.of(new RunNode(
                new StableId("node-canonical-missing"), ROLE, "inspect", "missing capability",
                List.of(), List.of(missing), "read")));

        CanonicalWorkflowApplicationService.LaunchResult blocked = service.launch(manifest);
        assertEquals(CanonicalWorkflowApplicationService.Status.BLOCKED, blocked.status());
        assertEquals("BLOCKED_NO_EXECUTOR", blocked.code());
        assertTrue(blocked.decisions().isEmpty());
        assertEquals(0, engine.calls);
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("canonical-router-p1-09.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR_A, "builtin-query",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()),
                "register-canonical-a"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR_A, 100,
                ExecutorStatus.AVAILABLE, "ready"));
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Canonical Org",
                OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Worker", "canonical worker",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Profile",
                "instructions", "memory:canonical", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-canonical"),
                ORG, PROFILE, EXECUTOR_A, 0, NOW.minusSeconds(1), NOW.plusSeconds(600)));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path root = tempDir.resolve("canonical-space");
        Files.createDirectories(root);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1),
                PROFILE, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "canonical mission", List.of(), List.of("accepted")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE, List.of(
                new PlanNode(new StableId("node-canonical-a"), "inspect", "first", List.of()),
                new PlanNode(new StableId("node-canonical-b"), "inspect", "second", List.of()),
                new PlanNode(new StableId("node-canonical-missing"), "inspect", "missing", List.of()))));
        missions.confirmPlan(MISSION, 1);
        var run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-canonical-p1-09")).value();
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions, resources,
                publisher, fixedClock());
        return new Fixture(router, run.runId());
    }

    private CanonicalRunManifest manifest(StableId runId, List<RunNode> nodes) {
        return new CanonicalRunManifest(new StableId("launch-canonical-p1-09"), ORG, MISSION,
                runId, 1, PROFILE, SPACE, new PolicySetRef(POLICY, 1), BINDING,
                SchemaVersion.V1_0, Duration.ofMinutes(1), Duration.ofMinutes(2),
                "trace-canonical-p1-09", "canonical goal", nodes, Map.of("prompt", "offline"));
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

    private record Fixture(ExecutorRouter router, StableId runId) {
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }

    private static final class RecordingWorkflowEngine implements WorkflowEnginePort {
        private int calls;
        private CanonicalRunManifest manifest;
        private Map<StableId, ExecutorRouter.RouteDecision> decisions = Map.of();

        @Override
        public ExecutionResult execute(CanonicalRunManifest manifest,
                                       Map<StableId, ExecutorRouter.RouteDecision> decisions) {
            calls++;
            this.manifest = manifest;
            this.decisions = Map.copyOf(decisions);
            return ExecutionResult.acceptedResult();
        }
    }
}
