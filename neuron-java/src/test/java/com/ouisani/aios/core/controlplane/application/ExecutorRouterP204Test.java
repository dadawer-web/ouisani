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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P2-04 acceptance tests for deterministic, explainable routing. */
class ExecutorRouterP204Test {

    private static final StableId ORG = new StableId("org-p2-04");
    private static final StableId ROLE = new StableId("role-p2-04");
    private static final StableId PROFILE = new StableId("profile-p2-04");
    private static final StableId EXECUTOR_A = new StableId("executor-a-p2-04");
    private static final StableId EXECUTOR_B = new StableId("executor-b-p2-04");
    private static final StableId CAPABILITY = new StableId("cap-p2-04");
    private static final StableId SPACE = new StableId("space-p2-04");
    private static final StableId POLICY = new StableId("policy-p2-04");
    private static final StableId BINDING = new StableId("binding-p2-04");
    private static final StableId MISSION = new StableId("mission-p2-04");
    private static final Instant NOW = Instant.parse("2026-02-04T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void priorityWinsBeforeCostAndSameInputHasStableExplainableDecision() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("priority"));

        ExecutorRouter.RouteRequest request = request(fixture, "node-a", "route-priority", requirement());
        ExecutorRouter.RoutingRequest constrained = new ExecutorRouter.RoutingRequest(request,
                new ExecutorRoutingConstraints(100, ExecutorRoutingFacts.LatencyTier.HIGH, 1), null);
        ExecutorRouter.RouteResult first = fixture.router.route(constrained);

        assertEquals(ExecutorRouter.Outcome.ROUTED, first.outcome());
        assertEquals(EXECUTOR_A, first.decision().registration().executorId(),
                "explicit assignment priority precedes cost and latency tie-breakers");
        assertNotNull(first.explanation());
        assertEquals(ExecutorRouter.RULES_VERSION, first.explanation().rulesVersion());
        assertEquals(first.decision().decisionId(), first.explanation().decisionId());
        assertTrue(first.explanation().candidates().stream().allMatch(candidate ->
                candidate.status() == ExecutorCandidateExplanation.Status.ELIGIBLE));

        ExecutorRouter.RouteResult repeated = fixture.router.route(constrained);
        assertEquals(ExecutorRouter.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(first.explanation().decisionId(), repeated.explanation().decisionId());
        assertEquals(first.explanation().candidates(), repeated.explanation().candidates());
    }

    @Test
    void costLimitSelectsBackupAndManualPreferenceStillRunsAllHardGates() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("backup"));
        fixture.facts.put(EXECUTOR_A, new ExecutorRoutingFacts(90,
                ExecutorRoutingFacts.LatencyTier.LOW, 2, 0, true, ""));
        fixture.facts.put(EXECUTOR_B, new ExecutorRoutingFacts(10,
                ExecutorRoutingFacts.LatencyTier.MEDIUM, 2, 0, true, ""));

        ExecutorRouter.RouteResult costLimited = fixture.router.route(new ExecutorRouter.RoutingRequest(
                request(fixture, "node-a", "route-cost", requirement()),
                new ExecutorRoutingConstraints(50, ExecutorRoutingFacts.LatencyTier.HIGH, 1), null));
        assertEquals(ExecutorRouter.Outcome.ROUTED, costLimited.outcome());
        assertEquals(EXECUTOR_B, costLimited.decision().registration().executorId());
        assertEquals(List.of("COST_LIMIT_EXCEEDED"), candidate(fixture, costLimited, EXECUTOR_A)
                .reasonCodes());

        ExecutorRouter.RouteResult manualBackup = fixture.router.route(new ExecutorRouter.RoutingRequest(
                request(fixture, "node-b", "route-manual-backup", requirement()),
                ExecutorRoutingConstraints.unbounded(), EXECUTOR_B));
        assertEquals(ExecutorRouter.Outcome.ROUTED, manualBackup.outcome());
        assertEquals(EXECUTOR_B, manualBackup.decision().registration().executorId());
        assertTrue(candidate(fixture, manualBackup, EXECUTOR_A).reasonCodes()
                .contains("MANUAL_PREFERENCE_NOT_MATCHED"));
    }

    @Test
    void disabledOfflineAndInsufficientGovernanceAreHardRejectsWithNoFallback() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("blocked"));
        fixture.registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR_A, 500,
                ExecutorStatus.DISABLED, "operator_disabled"));
        fixture.registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR_B, 500,
                ExecutorStatus.OFFLINE, "heartbeat_expired"));

        int eventsBeforeRouting = fixture.publisher.events.size();
        ExecutorRouter.RouteResult unavailable = fixture.router.route(
                request(fixture, "node-a", "route-unavailable", requirement()));
        assertEquals(ExecutorRouter.Outcome.BLOCKED, unavailable.outcome());
        assertEquals("BLOCKED_NO_EXECUTOR", unavailable.error().code());
        assertEquals("EXECUTOR_NOT_AVAILABLE_DISABLED",
                candidate(fixture, unavailable, EXECUTOR_A).reasonCodes().getFirst());
        assertEquals("EXECUTOR_NOT_AVAILABLE_OFFLINE",
                candidate(fixture, unavailable, EXECUTOR_B).reasonCodes().getFirst());
        assertEquals(eventsBeforeRouting, fixture.publisher.events.size(),
                "blocked route must not publish an execution event");

        Fixture governanceFixture = fixture(tempDir.resolve("governance"));
        CapabilityRequirement governed = new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.GOVERNED);
        ExecutorRouter.RouteResult governanceBlocked = governanceFixture.router.route(
                request(governanceFixture, "node-a", "route-governance", governed));
        assertEquals(ExecutorRouter.Outcome.BLOCKED, governanceBlocked.outcome());
        assertTrue(governanceBlocked.explanation().candidates().stream()
                .allMatch(candidate -> candidate.reasonCodes().getFirst()
                        .startsWith("EXECUTOR_GOVERNANCE_INSUFFICIENT_")));
    }

    @Test
    void protocolAndCapabilitySchemaVersionsAreHardFilters() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("schema"));
        ExecutorRouter.RouteRequest protocolMismatch = request(fixture, "node-a",
                "route-protocol-mismatch", requirement(), new SchemaVersion(2, 0));
        ExecutorRouter.RouteResult protocolBlocked = fixture.router.route(protocolMismatch);
        assertEquals(ExecutorRouter.Outcome.BLOCKED, protocolBlocked.outcome());
        assertTrue(protocolBlocked.explanation().candidates().stream()
                .allMatch(candidate -> candidate.reasonCodes()
                        .contains("PROTOCOL_VERSION_INCOMPATIBLE")));

        CapabilityRequirement schemaMismatch = new CapabilityRequirement(CAPABILITY,
                new SchemaVersion(2, 0), Set.of("read"), GovernanceLevel.MANAGED);
        ExecutorRouter.RouteResult capabilityBlocked = fixture.router.route(request(fixture, "node-b",
                "route-capability-schema", schemaMismatch));
        assertEquals(ExecutorRouter.Outcome.BLOCKED, capabilityBlocked.outcome());
        assertTrue(capabilityBlocked.explanation().candidates().stream()
                .allMatch(candidate -> candidate.reasonCodes().stream()
                        .anyMatch(reason -> reason.startsWith("CAPABILITY_REQUIREMENT_UNSATISFIED_"))));
    }

    @Test
    void latencyAndConcurrencyFactsCanBlockEveryCandidate() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("capacity"));
        fixture.facts.put(EXECUTOR_A, new ExecutorRoutingFacts(1,
                ExecutorRoutingFacts.LatencyTier.HIGH, 1, 1, true, ""));
        fixture.facts.put(EXECUTOR_B, new ExecutorRoutingFacts(1,
                ExecutorRoutingFacts.LatencyTier.LOW, 1, 1, true, ""));

        ExecutorRouter.RouteResult blocked = fixture.router.route(new ExecutorRouter.RoutingRequest(
                request(fixture, "node-a", "route-capacity", requirement()),
                new ExecutorRoutingConstraints(10, ExecutorRoutingFacts.LatencyTier.LOW, 1), null));
        assertEquals(ExecutorRouter.Outcome.BLOCKED, blocked.outcome());
        assertEquals(List.of("LATENCY_LIMIT_EXCEEDED"), candidate(fixture, blocked, EXECUTOR_A)
                .reasonCodes());
        assertEquals(List.of("CONCURRENCY_CAPACITY_EXCEEDED"), candidate(fixture, blocked, EXECUTOR_B)
                .reasonCodes());
    }

    @Test
    void explicitConstraintsWithoutObservedFactsFailClosed() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("missing-facts"));
        ExecutorRouter compatibilityRouter = new ExecutorRouter(fixture.registry,
                fixture.organizations, fixture.missions, fixture.resources, fixture.publisher,
                fixedClock());

        ExecutorRouter.RouteResult blocked = compatibilityRouter.route(new ExecutorRouter.RoutingRequest(
                request(fixture, "node-a", "route-missing-facts", requirement()),
                new ExecutorRoutingConstraints(100, ExecutorRoutingFacts.LatencyTier.HIGH, 1), null));

        assertEquals(ExecutorRouter.Outcome.BLOCKED, blocked.outcome());
        assertEquals("BLOCKED_NO_EXECUTOR", blocked.error().code());
        assertTrue(blocked.explanation().candidates().stream()
                .allMatch(candidate -> candidate.reasonCodes().equals(List.of("ROUTING_FACTS_UNAVAILABLE"))));
    }

    @Test
    void policyFactsAreARequiredHardGate() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("policy-facts"));
        fixture.facts.put(EXECUTOR_A, new ExecutorRoutingFacts(20,
                ExecutorRoutingFacts.LatencyTier.LOW, 2, 0, false, "POLICY_DENIED"));
        fixture.facts.put(EXECUTOR_B, new ExecutorRoutingFacts(10,
                ExecutorRoutingFacts.LatencyTier.LOW, 2, 0, false, "POLICY_DENIED"));

        ExecutorRouter.RouteResult blocked = fixture.router.route(
                request(fixture, "node-a", "route-policy-facts", requirement()));

        assertEquals(ExecutorRouter.Outcome.BLOCKED, blocked.outcome());
        assertEquals("BLOCKED_NO_EXECUTOR", blocked.error().code());
        assertTrue(blocked.explanation().candidates().stream()
                .allMatch(candidate -> candidate.reasonCodes().equals(List.of("POLICY_DENIED"))));
    }

    @Test
    void activeLeaseIsNotSilentlyReplacedWhenExecutorStateChanges() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("active-lease-state-change"));
        ExecutorRouter.RouteResult first = fixture.router.route(
                request(fixture, "node-a", "route-active-state", requirement()));
        assertEquals(ExecutorRouter.Outcome.ROUTED, first.outcome());

        fixture.registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR_A, 700,
                ExecutorStatus.QUARANTINED, "operator_quarantine"));
        int eventsAfterStateChange = fixture.publisher.events.size();
        ExecutorRouter.RouteResult attemptedReplacement = fixture.router.route(
                request(fixture, "node-a", "route-active-state-retry", requirement()));

        assertEquals(ExecutorRouter.Outcome.CONFLICT, attemptedReplacement.outcome());
        assertEquals("NODE_LEASE_ALREADY_ACTIVE", attemptedReplacement.error().code());
        assertEquals(eventsAfterStateChange, fixture.publisher.events.size(),
                "registry state changes must not create an implicit replacement or new lease");
    }

    @Test
    void replacementRequiresNewLeaseIdentitiesAndCarriesCausalDecision() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("replacement"));
        ExecutorRouter.RouteResult first = fixture.router.route(
                request(fixture, "node-a", "route-original", requirement()));
        assertEquals(ExecutorRouter.Outcome.ROUTED, first.outcome());
        assertEquals(ExecutorRouter.Outcome.CANCELLED, fixture.router.cancel(
                new ExecutorRouter.CancelRequest(ORG, fixture.runId, new StableId("node-a"),
                        "operator replacement", NOW)).outcome());

        ExecutorRouter.RouteResult replacement = fixture.router.route(
                request(fixture, "node-a", "route-replacement", requirement()));
        assertEquals(ExecutorRouter.Outcome.ROUTED, replacement.outcome());
        assertNotEquals(first.decision().instance().agentInstanceId(),
                replacement.decision().instance().agentInstanceId());
        assertNotEquals(first.decision().assignmentLease().leaseId(),
                replacement.decision().assignmentLease().leaseId());
        assertEquals(first.decision().decisionId(), replacement.decision().replacedDecisionId());
        assertEquals(first.decision().decisionId().value(), fixture.publisher.events.getLast()
                .envelope().payload().fields().get("replacedDecisionId"));
    }

    @Test
    void decisionIdIsDeterministicForSameInputBeforeAndAfterIdempotentRetry() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("stable"));
        ExecutorRouter.RoutingRequest firstRequest = new ExecutorRouter.RoutingRequest(
                request(fixture, "node-a", "route-stable", requirement()),
                ExecutorRoutingConstraints.unbounded(), null);

        ExecutorRouter.RouteResult first = fixture.router.route(firstRequest);
        ExecutorRouter.RouteResult second = fixture.router.route(firstRequest);
        assertEquals(ExecutorRouter.Outcome.IDEMPOTENT, second.outcome());
        assertEquals(first.explanation().decisionId(), second.explanation().decisionId());
        assertEquals(first.explanation().candidates(), second.explanation().candidates());
    }

    private static ExecutorCandidateExplanation candidate(Fixture fixture,
                                                           ExecutorRouter.RouteResult result,
                                                           StableId executorId) {
        return result.explanation().candidates().stream()
                .filter(value -> value.executorId().equals(executorId))
                .findFirst().orElseThrow();
    }

    private Fixture fixture(Path root) throws Exception {
        Files.createDirectories(root);
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(root.resolve("router-p2-04.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        register(registry, EXECUTOR_A, "register-a");
        register(registry, EXECUTOR_B, "register-b");

        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Router Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Worker", "offline worker",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Profile", "instructions",
                "memory:router", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-a-p2-04"), ORG,
                PROFILE, EXECUTOR_A, 0, NOW.minusSeconds(1), NOW.plusSeconds(600)));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-b-p2-04"), ORG,
                PROFILE, EXECUTOR_B, 1, NOW.minusSeconds(1), NOW.plusSeconds(600)));

        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path resourceRoot = root.resolve("resource-space");
        Files.createDirectories(resourceRoot);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file", resourceRoot.toString(),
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
                        new PlanNode(new StableId("node-b"), "inspect", "inspect", List.of()))));
        missions.confirmPlan(MISSION, 1);
        var run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-route")).value();

        Map<StableId, ExecutorRoutingFacts> facts = new HashMap<>();
        facts.put(EXECUTOR_A, new ExecutorRoutingFacts(20, ExecutorRoutingFacts.LatencyTier.MEDIUM,
                2, 0, true, ""));
        facts.put(EXECUTOR_B, new ExecutorRoutingFacts(10, ExecutorRoutingFacts.LatencyTier.LOW,
                2, 0, true, ""));
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions, resources,
                publisher, fixedClock(), (registration, organizationId, resourceSpaceId, at) ->
                facts.getOrDefault(registration.executorId(), ExecutorRoutingFacts.unspecified()));
        return new Fixture(router, publisher, registry, organizations, missions, resources,
                run.runId(), facts);
    }

    private void register(ExecutorRegistry registry, StableId id, String key) {
        registry.register(new ExecutorRegistry.RegistrationRequest(id, "adapter-p2-04",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()), key));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(id, 100,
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

    private static ExecutorRouter.RouteRequest request(Fixture fixture, String node, String key,
                                                        CapabilityRequirement capabilityRequirement) {
        return request(fixture, node, key, capabilityRequirement, SchemaVersion.V1_0);
    }

    private static ExecutorRouter.RouteRequest request(Fixture fixture, String node, String key,
                                                        CapabilityRequirement capabilityRequirement,
                                                        SchemaVersion protocolVersion) {
        return new ExecutorRouter.RouteRequest(new StableId(key), ORG, MISSION,
                fixture.runId(), new StableId(node), PROFILE,
                new StableId("instance-" + key), new StableId("assignment-lease-" + key),
                new StableId("policy-lease-" + key), BINDING, SPACE,
                new PolicySetRef(POLICY, 1), "read", protocolVersion,
                List.of(capabilityRequirement), Duration.ofMinutes(1), "trace-" + node, NOW);
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(ExecutorRouter router, RecordingPublisher publisher,
                           ExecutorRegistry registry,
                           OrganizationApplicationService organizations,
                           MissionApplicationService missions,
                           ResourceSpaceApplicationService resources,
                           StableId runId,
                           Map<StableId, ExecutorRoutingFacts> facts) {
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
