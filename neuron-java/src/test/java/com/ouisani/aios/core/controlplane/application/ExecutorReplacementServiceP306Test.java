package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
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
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Durable P3-06 replacement acceptance tests; no adapter or network is used. */
class ExecutorReplacementServiceP306Test {

    private static final StableId ORG = new StableId("org-p3-06");
    private static final StableId ROLE = new StableId("role-p3-06");
    private static final StableId PROFILE = new StableId("profile-p3-06");
    private static final StableId EXECUTOR_A = new StableId("executor-a-p3-06");
    private static final StableId EXECUTOR_B = new StableId("executor-b-p3-06");
    private static final StableId CAPABILITY = new StableId("capability-read-p3-06");
    private static final StableId SPACE = new StableId("space-p3-06");
    private static final StableId POLICY = new StableId("policy-p3-06");
    private static final StableId BINDING = new StableId("binding-p3-06");
    private static final StableId MISSION = new StableId("mission-p3-06");
    private static final StableId NODE = new StableId("node-p3-06");
    private static final StableId DELEGATOR = new StableId("delegator-p3-06");
    private static final StableId OLD_AGENT = new StableId("old-agent-p3-06");
    private static final StableId OLD_LEASE = new StableId("old-lease-p3-06");
    private static final StableId OLD_DELEGATION = new StableId("old-delegation-p3-06");
    private static final StableId NEW_AGENT = new StableId("new-agent-p3-06");
    private static final StableId NEW_LEASE = new StableId("new-lease-p3-06");
    private static final StableId NEW_POLICY_LEASE = new StableId("new-policy-lease-p3-06");
    private static final StableId NEW_DELEGATION = new StableId("new-delegation-p3-06");
    private static final StableId ROUTE_KEY = new StableId("replacement-route-p3-06");
    private static final Instant NOW = Instant.parse("2026-08-28T06:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void readOnlyNodeIsReplacedWithFreshIdentityAndEvidenceContinuity() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("success"));
        fixture.markOldExecutorOffline();

        ExecutorReplacementService.ReplacementResult result = fixture.replacement().replace(
                fixture.replacementRequest("replace-success", ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                        null, requirement(GovernanceLevel.MANAGED), EXECUTOR_B));

        assertEquals(ExecutorReplacementService.Outcome.ACCEPTED, result.outcome());
        assertEquals(EXECUTOR_A, result.oldExecutorId());
        assertEquals(EXECUTOR_B, result.newExecutorId());
        assertNotNull(result.newAgentInstanceId());
        assertNotNull(result.newExecutionLeaseId());
        assertNotNull(result.newDelegationId());

        var oldAgent = fixture.runtimeAgentLeases.findAgentInstance(ORG, fixture.runId, NODE, OLD_AGENT)
                .orElseThrow();
        var oldLease = fixture.runtimeAgentLeases.findLease(ORG, fixture.runId, NODE, OLD_LEASE)
                .orElseThrow();
        var newAgent = fixture.runtimeAgentLeases.findAgentInstance(ORG, fixture.runId, NODE,
                result.newAgentInstanceId()).orElseThrow();
        var newLease = fixture.runtimeAgentLeases.findLease(ORG, fixture.runId, NODE,
                result.newExecutionLeaseId()).orElseThrow();
        assertEquals(com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceLifecycleState.ORPHANED,
                oldAgent.state(), "old identity is terminally orphaned");
        assertEquals(com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLeaseLifecycleState.IN_DOUBT,
                oldLease.state(), "old lease was already invalidated by the offline boundary");
        assertEquals(com.ouisani.aios.core.controlplane.domain.runtime.AgentInstanceLifecycleState.CREATED,
                newAgent.state());
        assertEquals(com.ouisani.aios.core.controlplane.domain.runtime.ExecutionLeaseLifecycleState.ISSUED,
                newLease.state());
        assertFalse(fixture.runtimeAgentLeases.validateCallback(new RuntimeAgentLeaseRepository.Callback(
                ORG, fixture.runId, NODE, OLD_AGENT, OLD_LEASE, Fixture.OLD_POLICY_LEASE, NOW)).accepted());
        assertTrue(fixture.runtimeAgentLeases.validateCallback(new RuntimeAgentLeaseRepository.Callback(
                ORG, fixture.runId, NODE, result.newAgentInstanceId(), result.newExecutionLeaseId(),
                newLease.policyLeaseId(), NOW)).accepted());

        DelegationLease oldDelegation = fixture.delegations.find(OLD_DELEGATION).orElseThrow();
        DelegationLease newDelegation = fixture.delegations.find(result.newDelegationId()).orElseThrow();
        assertEquals(com.ouisani.aios.core.controlplane.domain.delegation.DelegationLeaseStatus.REVOKED,
                oldDelegation.status());
        assertEquals(com.ouisani.aios.core.controlplane.domain.delegation.DelegationLeaseStatus.ACTIVE,
                newDelegation.status());
        assertTrue(newDelegation.capabilitySet().contains("read"));
        assertEquals(SPACE, newDelegation.resourceScope().resourceSpace().resourceSpaceId());

        EvidenceRecord evidence = fixture.evidence.find(ORG, result.evidenceId()).orElseThrow();
        assertEquals(EvidenceStatus.VERIFIED, evidence.status());
        assertEquals(result.decision().decisionId(), evidence.routeDecisionId());
        assertEquals(result.newDelegationId(), evidence.delegationId());
        assertTrue(evidence.summary().contains("replacementOf=" + OLD_AGENT.value()));
        assertTrue(fixture.journal.events(ORG, fixture.runId).stream()
                .anyMatch(event -> "run.node.reassigned".equals(event.payload().kind())
                        && OLD_AGENT.equals(new StableId(event.payload().fields().get("replacementOf")))));
    }

    @Test
    void replacementIsDurablyIdempotentAndDoesNotReplayCompletedAction() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("idempotent"));
        fixture.markOldExecutorOffline();

        ExecutorReplacementService.ReplacementRequest request = fixture.replacementRequest(
                "replace-idempotent", ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                null, requirement(GovernanceLevel.MANAGED), EXECUTOR_B);
        ExecutorReplacementService.ReplacementResult first = fixture.replacement().replace(request);
        ExecutorReplacementService.ReplacementResult second = fixture.replacement().replace(request);
        assertEquals(ExecutorReplacementService.Outcome.ACCEPTED, first.outcome());
        assertEquals(ExecutorReplacementService.Outcome.IDEMPOTENT, second.outcome());
        assertEquals(first.newAgentInstanceId(), second.newAgentInstanceId());
        assertEquals(1, fixture.journal.events(ORG, fixture.runId).stream()
                .filter(event -> "run.node.reassigned".equals(event.payload().kind())).count());
        ExecutorReplacementService.ReplacementResult conflict = fixture.replacement().replace(
                fixture.replacementRequest("replace-idempotent",
                        ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                        null, requirement(GovernanceLevel.MANAGED), null));
        assertEquals(ExecutorReplacementService.Outcome.REJECTED, conflict.outcome());
        assertEquals("REPLACEMENT_IDEMPOTENCY_CONFLICT", conflict.reasonCode());

        Fixture completed = fixture(tempDir.resolve("completed"));
        completed.completeAction("completed-action-p3-06");
        completed.markOldExecutorOffline();
        ExecutorReplacementService.ReplacementResult blocked = completed.replacement().replace(
                completed.replacementRequest("replace-completed",
                        ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                        "completed-action-p3-06", requirement(GovernanceLevel.MANAGED), EXECUTOR_B));
        assertEquals(ExecutorReplacementService.Outcome.REJECTED, blocked.outcome());
        assertEquals("ACTION_ALREADY_COMPLETED", blocked.reasonCode());
        assertEquals(0, completed.journal.events(ORG, completed.runId).stream()
                .filter(event -> "run.node.reassigned".equals(event.payload().kind())).count());
    }

    @Test
    void compactOperatorCommandRebuildsContextFromCanonicalFacts() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("compact-command"));
        fixture.failAction("failed-action-p3-06");
        fixture.markOldExecutorOffline();

        ExecutorReplacementService.ReplacementResult result = fixture.replacement()
                .replaceForRun(new ExecutorReplacementService.ManualReplacementCommand(
                        new StableId("compact-replace-p3-06"), ORG, fixture.runId, NODE,
                        OLD_AGENT, OLD_LEASE, EXECUTOR_B,
                        ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                        null, "failed-action-p3-06", null,
                        "operator selected compatible backup", "operator-p3-06", NOW));

        assertEquals(ExecutorReplacementService.Outcome.ACCEPTED, result.outcome());
        assertEquals(EXECUTOR_B, result.newExecutorId());
        assertNotNull(result.newDelegationId());
        assertNotNull(result.evidenceId());
    }

    @Test
    void inDoubtActionAndUnsafeReferenceCannotReachRouter() throws Exception {
        Fixture fixture = fixture(tempDir.resolve("in-doubt"));
        fixture.markInDoubtAction("in-doubt-action-p3-06");
        fixture.markOldExecutorOffline();
        ExecutorReplacementService.ReplacementResult blocked = fixture.replacement().replace(
                fixture.replacementRequest("replace-in-doubt",
                        ExecutorReplacementService.ReplacementEligibility.RECONCILED_SAFE_TO_RETRY,
                        "in-doubt-action-p3-06", requirement(GovernanceLevel.MANAGED), EXECUTOR_B));
        assertEquals(ExecutorReplacementService.Outcome.REJECTED, blocked.outcome());
        assertEquals("ACTION_REPLACEMENT_BLOCKED", blocked.reasonCode());

        Fixture references = fixture(tempDir.resolve("references"));
        references.markOldExecutorOffline();
        ExecutorReplacementService replacement = references.replacementWith(
                context -> ExecutorReplacementService.ReferenceAuthorizer.ReferenceDecision.denied(
                        "REFERENCE_SCOPE_DENIED"));
        ExecutorReplacementService.ReplacementResult referenceBlocked = replacement.replace(
                references.replacementRequest("replace-reference",
                        ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                        null, requirement(GovernanceLevel.MANAGED), EXECUTOR_B));
        assertEquals("REFERENCE_SCOPE_DENIED", referenceBlocked.reasonCode());
        assertEquals(0, references.journal.events(ORG, references.runId).stream()
                .filter(event -> "run.node.reassigned".equals(event.payload().kind())).count());
    }

    @Test
    void noCompatibleExecutorBecomesWaitingAndGovernanceIsStillAHardGate() throws Exception {
        Fixture waiting = fixture(tempDir.resolve("waiting"));
        waiting.registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR_B, 200,
                ExecutorStatus.DISABLED, "operator_disabled"));
        waiting.markOldExecutorOffline();
        ExecutorReplacementService.ReplacementRequest request = waiting.replacementRequest(
                "replace-waiting", ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                null, requirement(GovernanceLevel.MANAGED), EXECUTOR_B);
        ExecutorReplacementService.ReplacementResult result = waiting.replacement().replace(request);
        assertEquals(ExecutorReplacementService.Outcome.WAITING_EXECUTOR, result.outcome());
        assertEquals("NO_COMPATIBLE_EXECUTOR", result.reasonCode());
        assertEquals(com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState.BLOCKED,
                waiting.runtimeStates.findNode(ORG, waiting.runId, NODE).orElseThrow().state());
        assertEquals(0, waiting.runtimeAgentLeases.findAgentInstances(ORG, waiting.runId).stream()
                .filter(value -> value.agentInstanceId().equals(NEW_AGENT)).count());
        assertEquals(ExecutorReplacementService.Outcome.IDEMPOTENT,
                waiting.replacement().replace(request).outcome());

        Fixture governance = fixture(tempDir.resolve("governance"));
        governance.markOldExecutorOffline();
        ExecutorReplacementService.ReplacementResult governanceResult = governance.replacement().replace(
                governance.replacementRequest("replace-governance",
                        ExecutorReplacementService.ReplacementEligibility.NOT_STARTED,
                        null, requirement(GovernanceLevel.GOVERNED), EXECUTOR_B));
        assertEquals(ExecutorReplacementService.Outcome.REJECTED, governanceResult.outcome());
        assertEquals("RUN_NODE_REQUIREMENTS_MISMATCH", governanceResult.reasonCode());
    }

    private Fixture fixture(Path root) throws Exception {
        Files.createDirectories(root);
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(root.resolve("replacement-p3-06.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        register(registry, EXECUTOR_A, "executor-a-p3-06");
        register(registry, EXECUTOR_B, "executor-b-p3-06");

        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createOrganization(new Organization(ORG, "P3-06 Org",
                        OrganizationStatus.ACTIVE)).outcome());
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createRole(new RoleDefinition(ROLE, ORG, "Reader", "read only",
                        List.of(requirement(GovernanceLevel.MANAGED)))).outcome());
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Reader profile",
                        "fixed read", "memory:p3-06", true)).outcome());
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-a-p3-06"),
                        ORG, PROFILE, EXECUTOR_A, 0, NOW.minusSeconds(1), NOW.plusSeconds(600))).outcome());
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-b-p3-06"),
                        ORG, PROFILE, EXECUTOR_B, 1, NOW.minusSeconds(1), NOW.plusSeconds(600))).outcome());

        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        Path resourceRoot = root.resolve("resource-space");
        Files.createDirectories(resourceRoot);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                resourceRoot.toString(), false, true, List.of(), null, "test"));
        PolicySetRef policyRef = new PolicySetRef(POLICY, 1);
        PolicySet legacyPolicy = new PolicySet(policyRef, ORG, Set.of("read"), Set.of(SPACE));
        resources.createPolicySet(legacyPolicy);
        PolicyBinding legacyBinding = new PolicyBinding(BINDING, ORG, policyRef, PROFILE, null);
        resources.bindPolicy(legacyBinding);
        PolicyVersionApplicationService policies = new PolicyVersionApplicationService(
                database, publisher, clock);
        assertTrue(policies.bindLegacyPolicyWithProjection(legacyBinding, "p3-06-test").accepted());

        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, clock, policies);
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, policyRef,
                "read one fixture", List.of(), List.of("read complete")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(NODE, "read", "read fixture", List.of()))));
        missions.confirmPlan(MISSION, 1);
        var run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "run-p3-06", BINDING, "p3-06-test")).value();

        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        RuntimeStateRepository runtimeStates = new RuntimeStateRepository(database);
        RuntimeAgentLeaseRepository runtimeAgentLeases = journal.runtimeAgentLeases();
        DelegationLeaseService delegations = new DelegationLeaseService(database, clock);
        ActionLedgerRepository actionLedger = new ActionLedgerRepository(database);
        EvidenceRepository evidence = new EvidenceRepository(database);
        RunCheckpointRepository checkpoints = new RunCheckpointRepository(database);
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions, resources,
                publisher, clock, policies);

        Fixture fixture = new Fixture(database, registry, missions, policies, router, journal,
                runtimeStates, runtimeAgentLeases, delegations, actionLedger, evidence, checkpoints,
                clock, run.runId(), run.organizationVersionId(), policyRef, BINDING);
        fixture.mountInitialRoute();
        return fixture;
    }

    private void register(ExecutorRegistry registry, StableId id, String key) {
        registry.register(new ExecutorRegistry.RegistrationRequest(id, "adapter-p3-06",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()), key));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(id, 100,
                ExecutorStatus.AVAILABLE, "ready"));
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "read", SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static CapabilityRequirement requirement(GovernanceLevel governance) {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), governance);
    }

    private record Fixture(SqliteConnectionFactory database,
                           ExecutorRegistry registry,
                           MissionApplicationService missions,
                           PolicyVersionApplicationService policies,
                           ExecutorRouter router,
                           SqliteRunControlJournal journal,
                           RuntimeStateRepository runtimeStates,
                           RuntimeAgentLeaseRepository runtimeAgentLeases,
                           DelegationLeaseService delegations,
                           ActionLedgerRepository actionLedger,
                           EvidenceRepository evidence,
                           RunCheckpointRepository checkpoints,
                           Clock clock,
                           StableId runId,
                           StableId organizationVersionId,
                           PolicySetRef policyRef,
                           StableId policyBindingId) {
        private static final StableId OLD_POLICY_LEASE = new StableId("old-policy-lease-p3-06");

        private void mountInitialRoute() {
            ExecutorRouter.RouteRequest request = new ExecutorRouter.RouteRequest(
                    ROUTE_KEY, ORG, MISSION, runId, NODE, PROFILE, OLD_AGENT, OLD_LEASE,
                    OLD_POLICY_LEASE, policyBindingId, SPACE, policyRef, "read", SchemaVersion.V1_0,
                    List.of(requirement(GovernanceLevel.MANAGED)), Duration.ofMinutes(5),
                    "trace-p3-06", NOW, Duration.ofHours(1), ROLE);
            ExecutorRouter.RouteResult routed = router.routeForRunControl(request);
            assertEquals(ExecutorRouter.Outcome.ROUTED, routed.outcome());
            ExecutorRouter.RouteDecision decision = routed.decision();
            Map<String, String> fields = Map.of(
                    "nodeId", NODE.value(),
                    "assignmentId", decision.assignment().assignmentId().value(),
                    "adapterType", decision.registration().adapterType(),
                    "decisionId", decision.decisionId().value(),
                    "rulesVersion", decision.rulesVersion(),
                    "roleId", ROLE.value(),
                    "assignmentLeaseId", OLD_LEASE.value(),
                    "policyLeaseId", OLD_POLICY_LEASE.value(),
                    "leaseExpiresAt", Long.toString(decision.assignmentLease().expiresAt().toEpochMilli()),
                    "state", "NOT_STARTED");
            EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                    new StableId("event-initial-route-p3-06"), ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                    journal.nextSequence(ORG, runId), NOW, "trace-p3-06",
                    new EventPayload.Data("run.node.routed", fields), ORG, EXECUTOR_A, PROFILE,
                    OLD_AGENT, SPACE, MISSION, runId, NODE, POLICY);
            EvidenceRecord routeEvidence = new EvidenceRecord(
                    new StableId("evidence-initial-route-p3-06"), ORG, runId, null, null, null,
                    null, null, null, null, null, "INITIAL_ROUTE",
                    "initial route is awaiting execution", NOW, EvidenceStatus.EVIDENCE_GAP,
                    "EXECUTION_RESULT_NOT_AVAILABLE", null);
            assertTrue(journal.append(event, routeEvidence).accepted());
            MissionApplicationService.ServiceResult<com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef> delegatorResult =
                    missions.recordAgentInstance(NODE,
                    new com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef(
                            DELEGATOR, runId, PROFILE, ROLE, EXECUTOR_A), "CREATED");
            assertEquals(MissionApplicationService.Outcome.CREATED, delegatorResult.outcome(),
                    () -> delegatorResult.error() == null ? "no error"
                            : delegatorResult.error().code() + ":" + delegatorResult.error().message());
            DelegationLeaseService.ServiceResult<DelegationLease> issued = delegations.issueRoot(
                    new DelegationLeaseService.RootRequest(OLD_DELEGATION, ORG, runId, null,
                            DELEGATOR, OLD_AGENT, Set.of("read"),
                            new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("read")),
                            DelegationBudget.of(3), NOW, NOW.plusSeconds(300), "initial route"));
            assertEquals(DelegationLeaseService.Outcome.ISSUED, issued.outcome());
        }

        private void markOldExecutorOffline() {
            assertEquals(EXECUTOR_A, runtimeAgentLeases.markExecutorUnavailable(
                    EXECUTOR_A, NOW, "OFFLINE").executorId());
        }

        private void completeAction(String actionId) {
            var claimed = actionLedger.claim(new ActionLedgerRepository.ClaimCommand(
                    actionId, "idem-" + actionId, "digest-" + actionId, ORG, runId, NODE,
                    OLD_AGENT, EXECUTOR_A, OLD_DELEGATION, null, null, "FileTool", "read",
                    "fixture", 1, NOW));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());
            actionLedger.complete(new ActionLedgerRepository.ActionCompletion(ORG, runId, actionId,
                    actionLedger.ownerToken(), claimed.record().version(), "result-ref-" + actionId,
                    "read completed", NOW));
            assertEquals(ActionLedgerState.COMPLETED,
                    actionLedger.findByActionId(ORG, runId, actionId).orElseThrow().state());
        }

        private void failAction(String actionId) {
            var claimed = actionLedger.claim(new ActionLedgerRepository.ClaimCommand(
                    actionId, "idem-" + actionId, "sha256:failed-action-digest-p3-06", ORG, runId, NODE,
                    OLD_AGENT, EXECUTOR_A, OLD_DELEGATION, null, null, "FileTool", "read",
                    "fixture", 1, NOW));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());
            actionLedger.fail(new ActionLedgerRepository.ActionFailure(ORG, runId, actionId,
                    actionLedger.ownerToken(), claimed.record().version(), "safe retry fixture", NOW));
            assertEquals(ActionLedgerState.FAILED,
                    actionLedger.findByActionId(ORG, runId, actionId).orElseThrow().state());
        }

        private void markInDoubtAction(String actionId) {
            var claimed = actionLedger.claim(new ActionLedgerRepository.ClaimCommand(
                    actionId, "idem-" + actionId, "digest-" + actionId, ORG, runId, NODE,
                    OLD_AGENT, EXECUTOR_A, OLD_DELEGATION, null, null, "FileTool", "read",
                    "fixture", 1, NOW));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());
            actionLedger.markInDoubt(new ActionLedgerRepository.InDoubtCommand(ORG, runId, actionId,
                    actionLedger.ownerToken(), claimed.record().version(), "offline during call", NOW));
        }

        private ExecutorReplacementService.ReferenceAuthorizer referenceAuthorizer() {
            return ExecutorReplacementService.ReferenceAuthorizer.allowNoReferences();
        }

        private ExecutorReplacementService replacementWith(
                ExecutorReplacementService.ReferenceAuthorizer authorizer) {
            return new ExecutorReplacementService(router, missions, missions.organizationVersions(),
                    policies, runtimeStates, runtimeAgentLeases, delegations, actionLedger,
                    evidence, checkpoints, journal, authorizer, clock);
        }

        private ExecutorReplacementService replacement() {
            return replacementWith(referenceAuthorizer());
        }

        private ExecutorReplacementService.ReplacementRequest replacementRequest(
                String key, ExecutorReplacementService.ReplacementEligibility eligibility,
                String actionId, CapabilityRequirement requirement, StableId preferredExecutor) {
            ExecutorRouter.RouteRequest route = new ExecutorRouter.RouteRequest(
                    new StableId(key), ORG, MISSION, runId, NODE, PROFILE, NEW_AGENT, NEW_LEASE,
                    NEW_POLICY_LEASE, policyBindingId, SPACE, policyRef, "read", SchemaVersion.V1_0,
                    List.of(requirement), Duration.ofMinutes(5), "trace-" + key, NOW,
                    Duration.ofHours(1), ROLE);
            return new ExecutorReplacementService.ReplacementRequest(
                    new StableId(key), ORG, runId, NODE, OLD_AGENT, OLD_LEASE, OLD_DELEGATION,
                    organizationVersionId, route, preferredExecutor, eligibility, null, actionId,
                    ExecutorReplacementService.ReplacementReferences.none(), NEW_DELEGATION,
                    Set.of("read"), new DelegationResourceScope(new ResourceSpaceRef(SPACE),
                    Set.of("read")), DelegationBudget.of(1), "executor heartbeat expired", "operator-p3-06");
        }
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<EventEnvelope> events = new ArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event.envelope());
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
