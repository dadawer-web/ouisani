package com.ouisani.aios.core.controlplane.application;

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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExecutorRouterTest {

    private static final StableId ORG = new StableId("org-p1-09");
    private static final StableId ROLE = new StableId("role-p1-09");
    private static final StableId PROFILE = new StableId("profile-p1-09");
    private static final StableId EXECUTOR_A = new StableId("executor-a-p1-09");
    private static final StableId EXECUTOR_B = new StableId("executor-b-p1-09");
    private static final StableId CAPABILITY = new StableId("cap-p1-09");
    private static final StableId SPACE = new StableId("space-p1-09");
    private static final StableId POLICY = new StableId("policy-p1-09");
    private static final StableId BINDING = new StableId("binding-p1-09");
    private static final StableId MISSION = new StableId("mission-p1-09");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void routerChoosesAvailableCompatibleAssignmentAndGuardsCallbacks() throws Exception {
        Fixture fixture = fixture();
        ExecutorRouter.RouteRequest request = request(fixture.runId, "node-a", "route-a", List.of(requirement()));
        ExecutorRouter.RouteResult routed = fixture.router.route(request);
        assertEquals(ExecutorRouter.Outcome.ROUTED, routed.outcome());
        assertEquals(EXECUTOR_A, routed.decision().registration().executorId(),
                "priority chooses the first compatible available assignment");
        assertEquals(ExecutorRouter.Outcome.IDEMPOTENT, fixture.router.route(request).outcome());
        assertEquals(ExecutorRouter.Outcome.ACCEPTED,
                fixture.router.validateCallback(callback(request, routed)).outcome());
        assertEquals(ExecutorRouter.Outcome.CANCELLED,
                fixture.router.cancel(new ExecutorRouter.CancelRequest(ORG, fixture.runId,
                        new StableId("node-a"), "user requested", NOW)).outcome());
        assertEquals("LEASE_EXPIRED_OR_REVOKED",
                fixture.router.validateCallback(callback(request, routed)).error().code());
        assertTrue(fixture.publisher.events.stream().anyMatch(event ->
                event.envelope().type() == ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED));
    }

    @Test
    void noCompatibleExecutorBlocksWithoutGlobalFallbackOrEvent() throws Exception {
        Fixture fixture = fixture();
        int before = fixture.publisher.events.size();
        ExecutorRouter.RouteResult blocked = fixture.router.route(
                request(fixture.runId, "node-missing", "route-missing", List.of(new CapabilityRequirement(
                        new StableId("missing-capability"), SchemaVersion.V1_0,
                        Set.of("execute"), GovernanceLevel.MANAGED))));
        assertEquals(ExecutorRouter.Outcome.BLOCKED, blocked.outcome());
        assertEquals("BLOCKED_NO_EXECUTOR", blocked.error().code());
        assertNull(blocked.decision());
        assertEquals(before, fixture.publisher.events.size(),
                "blocked routing must not emit a started event");
    }

    @Test
    void expiredLeaseRejectsOldCallbackAndASecondNodeCanUseAnotherRoute() throws Exception {
        Fixture fixture = fixture();
        ExecutorRouter.RouteRequest shortRequest = new ExecutorRouter.RouteRequest(
                new StableId("route-short"), ORG, MISSION, fixture.runId, new StableId("node-short"), PROFILE,
                new StableId("instance-short"), new StableId("assignment-lease-short"),
                new StableId("policy-lease-short"), BINDING, SPACE, new PolicySetRef(POLICY, 1),
                "read", SchemaVersion.V1_0, List.of(requirement()), Duration.ofSeconds(1),
                "trace-short", NOW);
        ExecutorRouter.RouteResult routed = fixture.router.route(shortRequest);
        assertEquals(ExecutorRouter.Outcome.ROUTED, routed.outcome());
        assertEquals("LEASE_EXPIRED_OR_REVOKED", fixture.router.validateCallback(
                new ExecutorRouter.RouteCallback(ORG, fixture.runId, new StableId("node-short"),
                        routed.decision().instance().agentInstanceId(),
                        routed.decision().assignmentLease().leaseId(),
                        routed.decision().policyLease().leaseId(), NOW.plusSeconds(2))).error().code());

        ExecutorRouter.RouteResult second = fixture.router.route(
                request(fixture.runId, "node-b", "route-b", List.of(requirement())));
        assertEquals(ExecutorRouter.Outcome.ROUTED, second.outcome());
        assertNotEquals(routed.decision().instance().agentInstanceId(),
                second.decision().instance().agentInstanceId());
    }

    @Test
    void offlineOrQuarantinedExecutorIsExcludedAndSameRequirementUsesSecondAdapter() throws Exception {
        Fixture fixture = fixture();
        assertEquals(ExecutorRegistry.Outcome.UPDATED,
                fixture.registry.quarantine(EXECUTOR_A, 200, "health_probe_failed").outcome());

        ExecutorRouter.RouteResult routed = fixture.router.route(
                request(fixture.runId, "node-a", "route-second-adapter", List.of(requirement())));
        assertEquals(ExecutorRouter.Outcome.ROUTED, routed.outcome());
        assertEquals(EXECUTOR_B, routed.decision().registration().executorId());

        fixture.registry.quarantine(EXECUTOR_B, 201, "health_probe_failed");
        ExecutorRouter.RouteResult blocked = fixture.router.route(
                request(fixture.runId, "node-b", "route-no-adapter", List.of(requirement())));
        assertEquals(ExecutorRouter.Outcome.BLOCKED, blocked.outcome());
        assertEquals("BLOCKED_NO_EXECUTOR", blocked.error().code());
    }

    @Test
    void leaseLongerThanRunBudgetIsRejectedBeforeExecutorSelection() throws Exception {
        Fixture fixture = fixture();
        ExecutorRouter.RouteRequest request = new ExecutorRouter.RouteRequest(
                new StableId("route-over-budget"), ORG, MISSION, fixture.runId,
                new StableId("node-b"), PROFILE, new StableId("instance-over-budget"),
                new StableId("assignment-lease-over-budget"),
                new StableId("policy-lease-over-budget"), BINDING, SPACE,
                new PolicySetRef(POLICY, 1), "read", SchemaVersion.V1_0,
                List.of(requirement()), Duration.ofMinutes(1), "trace-over-budget", NOW,
                Duration.ofSeconds(1));
        int before = fixture.publisher.events.size();
        ExecutorRouter.RouteResult rejected = fixture.router.route(request);
        assertEquals(ExecutorRouter.Outcome.REJECTED, rejected.outcome());
        assertEquals("LEASE_EXCEEDS_BUDGET", rejected.error().code());
        assertEquals(before, fixture.publisher.events.size());
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("router-p1-09.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        register(registry, EXECUTOR_A, "register-a", 0);
        register(registry, EXECUTOR_B, "register-b", 1);
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Router Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Worker", "offline worker",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Profile", "instructions",
                "memory:router", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-a-p1-09"), ORG,
                PROFILE, EXECUTOR_A, 0, NOW.minusSeconds(1), NOW.plusSeconds(600)));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-b-p1-09"), ORG,
                PROFILE, EXECUTOR_B, 1, NOW.minusSeconds(1), NOW.plusSeconds(600)));

        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path root = tempDir.resolve("router-space");
        Files.createDirectories(root);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), PROFILE, null));

        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, new PolicySetRef(POLICY, 1),
                "route mission", List.of(), List.of("node accepted")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-a"), "inspect", "inspect", List.of()),
                        new PlanNode(new StableId("node-b"), "inspect", "inspect", List.of()),
                        new PlanNode(new StableId("node-short"), "inspect", "inspect", List.of()),
                        new PlanNode(new StableId("node-missing"), "inspect", "inspect", List.of()))));
        missions.confirmPlan(MISSION, 1);
        var run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-route")).value();
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions, resources,
                publisher, fixedClock());
        return new Fixture(router, publisher, registry, run.runId());
    }

    private void register(ExecutorRegistry registry, StableId id, String key, int priority) {
        registry.register(new ExecutorRegistry.RegistrationRequest(id, "adapter-" + priority,
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()), key));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(id, 100 + priority,
                ExecutorStatus.AVAILABLE, "ready"));
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "inspection", SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static CapabilityRequirement requirement() {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static ExecutorRouter.RouteRequest request(StableId runId, String node, String key,
                                                       List<CapabilityRequirement> requirements) {
        return new ExecutorRouter.RouteRequest(new StableId(key), ORG, MISSION, runId,
                new StableId(node), PROFILE, new StableId("instance-" + node),
                new StableId("assignment-lease-" + node), new StableId("policy-lease-" + node),
                BINDING, SPACE, new PolicySetRef(POLICY, 1), "read", SchemaVersion.V1_0,
                requirements, Duration.ofMinutes(1), "trace-" + node, NOW);
    }

    private static ExecutorRouter.RouteCallback callback(ExecutorRouter.RouteRequest request,
                                                          ExecutorRouter.RouteResult result) {
        return new ExecutorRouter.RouteCallback(ORG, request.runId(), request.nodeId(),
                result.decision().instance().agentInstanceId(),
                result.decision().assignmentLease().leaseId(),
                result.decision().policyLease().leaseId(), NOW);
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(ExecutorRouter router, RecordingPublisher publisher,
                           ExecutorRegistry registry, StableId runId) {
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
