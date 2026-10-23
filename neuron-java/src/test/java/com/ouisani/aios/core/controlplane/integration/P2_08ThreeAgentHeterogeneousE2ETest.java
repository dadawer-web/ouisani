package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionService;
import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceAgentMessageReferenceAuthorizer;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseAgentMessageAuthorizer;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationOperationsQueryService;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationVersionApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.application.SqliteRunControlJournal;
import com.ouisani.aios.core.controlplane.application.UsageFactRepository;
import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.mission.RunStatus;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersionStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.memory.providers.MemoryDomain;
import com.ouisani.aios.core.memory.providers.MemoryRecord;
import com.ouisani.aios.core.memory.providers.SqliteMemoryProvider;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2-08 deterministic three-agent/two-executor collaboration rehearsal.
 *
 * <p>This is an acceptance fixture only.  It exercises the real application,
 * repository, routing, delegation, approval, evidence and memory boundaries,
 * while the Executor transport and side-effect leaf are deterministic fakes.
 * It does not add a scheduler, recovery loop or provider integration.</p>
 */
class P2_08ThreeAgentHeterogeneousE2ETest {

    private static final Instant NOW = Instant.parse("2026-08-24T00:00:00Z");
    private static final StableId ORG = new StableId("org-p2-08");
    private static final StableId ROLE_COORDINATOR = new StableId("role-coordinator-p2-08");
    private static final StableId ROLE_COLLECTOR = new StableId("role-collector-p2-08");
    private static final StableId ROLE_VERIFIER = new StableId("role-verifier-p2-08");
    private static final StableId PROFILE_COORDINATOR = new StableId("profile-coordinator-p2-08");
    private static final StableId PROFILE_COLLECTOR = new StableId("profile-collector-p2-08");
    private static final StableId PROFILE_VERIFIER = new StableId("profile-verifier-p2-08");
    private static final StableId EXECUTOR_BUILTIN = new StableId("executor-builtin-p2-08");
    private static final StableId EXECUTOR_HTTP = new StableId("executor-http-p2-08");
    private static final StableId CAP_COORDINATE = new StableId("cap-coordinate-p2-08");
    private static final StableId CAP_COLLECT = new StableId("cap-collect-p2-08");
    private static final StableId CAP_VERIFY = new StableId("cap-verify-p2-08");
    private static final StableId SPACE = new StableId("space-p2-08");
    private static final StableId POLICY = new StableId("policy-p2-08");
    private static final StableId MISSION = new StableId("mission-p2-08");
    private static final StableId PLAN = new StableId("plan:" + MISSION.value() + ":v1");
    private static final StableId NODE_COORDINATOR = new StableId("node-coordinator-p2-08");
    private static final StableId NODE_COLLECTOR = new StableId("node-collector-p2-08");
    private static final StableId NODE_VERIFIER = new StableId("node-verifier-p2-08");
    private static final StableId BINDING_COORDINATOR = new StableId("binding-coordinator-p2-08");
    private static final StableId BINDING_COLLECTOR = new StableId("binding-collector-p2-08");
    private static final StableId BINDING_VERIFIER = new StableId("binding-verifier-p2-08");

    @TempDir
    Path tempDir;

    @Test
    void twentyRunsKeepHandoffsScopedAndAllowOnlyOneGovernedAction() throws Exception {
        Fixture fixture = fixture();
        assertEquals(BuiltinFakeAdapter.class, fixture.builtin.getClass());
        assertEquals(HttpFakeAdapter.class, fixture.http.getClass());
        assertFalse(fixture.builtin.getClass().equals(fixture.http.getClass()));
        assertEquals(OrganizationVersionStatus.PUBLISHED, fixture.organizationVersion.status());
        assertEquals(3, fixture.organizationVersion.roles().size());
        assertEquals(3, fixture.organizationVersion.profiles().size());
        assertTrue(fixture.organizationVersion.assignments().size() >= 5,
                "the published snapshot must include primary and backup assignments");

        List<RunTrace> traces = new ArrayList<>();
        int expectedTerminalRuns = 0;
        for (int index = 1; index <= 20; index++) {
            RunTrace trace = runOnce(fixture, index);
            traces.add(trace);
            RunApplicationService.RunSnapshot runSnapshot = fixture.runs
                    .snapshot(ORG, trace.run.runId()).orElseThrow();
            assertEquals(RunApplicationService.RunControlStatus.SUCCEEDED,
                    runSnapshot.status(),
                    "all three terminal node outcomes must advance the durable Run");
            assertEquals(RunApplicationService.NodeExecutionStatus.SUCCEEDED,
                    runSnapshot.nodes().get(NODE_COORDINATOR).status());
            assertEquals(RunApplicationService.NodeExecutionStatus.SUCCEEDED,
                    runSnapshot.nodes().get(NODE_COLLECTOR).status());
            assertEquals(RunApplicationService.NodeExecutionStatus.SUCCEEDED,
                    runSnapshot.nodes().get(NODE_VERIFIER).status());
            assertEquals(AgentAdapter.ResultStatus.SUCCEEDED,
                    fixture.http.resultStatus(trace.run.runId()));
            assertTrue(trace.executionResult.resultId() != null);
            expectedTerminalRuns++;
        }

        assertTrue(expectedTerminalRuns >= 19);
        assertEquals(20, fixture.http.resultCallCount.get(),
                "approved action must reach the fake side-effect leaf once per Run");
        assertEquals(20, fixture.http.startCalls.get());

        // A callback from another Run is rejected before message delivery.
        RunTrace first = traces.getFirst();
        RunTrace second = traces.get(1);
        AgentMessageEnvelope crossRun = resultMessage(
                "message-cross-run-p2-08", second.run.runId(), first.verifier.instance(),
                second.coordinator.instance(), first.childDelegation, first.artifactId);
        AgentMessageService.SendResult crossRunResult = fixture.messages.send(crossRun);
        assertEquals(AgentMessageService.Outcome.REJECTED, crossRunResult.outcome());
        assertEquals("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH", crossRunResult.reasonCode());

        long sentMessages = fixture.messages.findByRun(ORG, first.run.runId()).size();
        assertEquals(2, sentMessages);
        assertTrue(fixture.messages.findByRun(ORG, first.run.runId()).stream()
                .allMatch(value -> first.run.runId().equals(value.message().runId())));

        OrganizationOperationsQueryService.Snapshot operations = fixture.operations.query(
                new OrganizationOperationsQueryService.Query(ORG, null,
                        NOW.minusSeconds(1), NOW.plusSeconds(3600)));
        assertEquals(20, operations.actionRisk().stream()
                .mapToLong(OrganizationOperationsQueryService.Count::count).sum());
        assertEquals(20, operations.approvals().statuses().stream()
                .filter(value -> "CONSUMED".equals(value.key()))
                .mapToLong(OrganizationOperationsQueryService.Count::count).sum());
        assertEquals(0, operations.approvals().waiting());
        assertTrue(operations.usage().known(),
                "the adapter-reported usage fact must be visible to Operations");
        assertEquals(20 * 11L, operations.usage().inputTokens());
        assertEquals(20 * 7L, operations.usage().outputTokens());
        assertEquals("USD", operations.usage().currency());
        assertTrue(operations.budget().known(),
                "the adapter-reported budget fact must be visible to Operations");
        assertEquals(20L, operations.budget().used());
        assertEquals(60L, operations.budget().limit());

        Map<String, List<MemoryRecord>> memoryRecords = fixture.memory.loadAllRecords();
        for (RunTrace trace : traces) {
            assertEquals(fixture.organizationVersion.organizationVersionId(),
                    fixture.missions.findRun(trace.run.runId()).orElseThrow()
                            .organizationVersionId());
            assertTrue(fixture.messages.findByRun(ORG, trace.run.runId()).size() >= 2);
            assertEquals(1, fixture.evidence.findArtifacts(ORG, trace.run.runId()).size());
            assertTrue(fixture.evidence.findEvidenceForRun(ORG, trace.run.runId()).stream()
                    .anyMatch(value -> trace.executionResult.resultId().equals(value.resultId())));
            assertTrue(fixture.memory.retrieve(trace.collector.instance().agentInstanceId().value(),
                    "artifact").contains(trace.artifactId.value()));
            for (RunTrace other : traces) {
                if (!trace.run.runId().equals(other.run.runId())) {
                    String agentId = trace.collector.instance().agentInstanceId().value();
                    assertTrue(memoryRecords.getOrDefault(agentId, List.of()).stream()
                            .noneMatch(record -> record.content()
                                    .equals("artifact " + other.artifactId.value())),
                            "memory for " + agentId + " must not contain " + other.artifactId.value());
                }
            }
        }
    }

    private RunTrace runOnce(Fixture fixture, int index) throws Exception {
        StableId runStartKey = new StableId("start-p2-08-" + index);
        RunRecord run = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, runStartKey.value())).value();
        assertEquals(MISSION, run.missionId());
        assertEquals(fixture.organizationVersion.organizationVersionId(), run.organizationVersionId());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                fixture.runs.registerRun(new RunApplicationService.RunRegistration(
                        ORG, MISSION, run.runId(), SPACE, POLICY,
                        "trace-p2-08-" + index, NOW,
                        List.of(NODE_COORDINATOR, NODE_COLLECTOR, NODE_VERIFIER))).outcome());

        RouteBundle coordinator = route(fixture, run.runId(), index, NODE_COORDINATOR,
                PROFILE_COORDINATOR, BINDING_COORDINATOR, ROLE_COORDINATOR,
                CAP_COORDINATE, "read", "coordinate");
        RouteBundle collector = route(fixture, run.runId(), index, NODE_COLLECTOR,
                PROFILE_COLLECTOR, BINDING_COLLECTOR, ROLE_COLLECTOR,
                CAP_COLLECT, "read", "collect");
        RouteBundle verifier = route(fixture, run.runId(), index, NODE_VERIFIER,
                PROFILE_VERIFIER, BINDING_VERIFIER, ROLE_VERIFIER,
                CAP_VERIFY, "write", "verify");

        if (index == 20) {
            assertEquals(ExecutorRegistry.Outcome.UPDATED,
                    fixture.registry.quarantine(EXECUTOR_BUILTIN,
                            NOW.toEpochMilli() + 10, "p2_08_primary_disabled").outcome());
            ExecutorRouter.RouteRequest replacementRequest = request(fixture, run.runId(), index + 100,
                    NODE_COLLECTOR,
                    PROFILE_COLLECTOR, BINDING_COLLECTOR, ROLE_COLLECTOR,
                    CAP_COLLECT, "read", "collect");
            RunApplicationService.RouteControlResult reassigned = fixture.runs.manualReassign(
                    new RunApplicationService.ManualReassignCommand(
                            replacementRequest, EXECUTOR_HTTP));
            assertEquals(RunApplicationService.Outcome.ACCEPTED, reassigned.outcome());
            assertEquals(EXECUTOR_HTTP, reassigned.decision().registration().executorId());
            assertFalse(collector.decision().instance().agentInstanceId()
                    .equals(reassigned.decision().instance().agentInstanceId()));
            assertFalse(collector.decision().assignmentLease().leaseId()
                    .equals(reassigned.decision().assignmentLease().leaseId()));
            assertTrue(reassigned.decision().candidates().stream().anyMatch(candidate ->
                    candidate.executorId().equals(EXECUTOR_BUILTIN)
                            && candidate.reasonCodes().contains("EXECUTOR_NOT_AVAILABLE_QUARANTINED")));
            collector = new RouteBundle(replacementRequest, reassigned.decision());
        }

        markSucceeded(fixture.runs, coordinator.decision);
        markSucceeded(fixture.runs, collector.decision);

        DelegationResourceScope parentScope = scope("read", "write");
        StableId rootDelegationId = new StableId("delegation-root-p2-08-" + index);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                fixture.delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        rootDelegationId, ORG, run.runId(), null,
                        coordinator.decision.instance().agentInstanceId(),
                        collector.decision.instance().agentInstanceId(),
                        Set.of(CAP_COLLECT.value(), CAP_VERIFY.value()), parentScope, DelegationBudget.of(4),
                        NOW, NOW.plus(Duration.ofMinutes(20)), "coordinator-to-collector")).outcome());

        StableId childDelegationId = new StableId("delegation-child-p2-08-" + index);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                fixture.delegations.issueChild(new DelegationLeaseService.ChildRequest(
                        childDelegationId, ORG, run.runId(), rootDelegationId,
                        collector.decision.instance().agentInstanceId(),
                        verifier.decision.instance().agentInstanceId(), Set.of(CAP_VERIFY.value()),
                        scope("write"), DelegationBudget.of(2), NOW,
                        NOW.plus(Duration.ofMinutes(10)), "collector-to-verifier")).outcome());

        AgentMessageEnvelope unauthorized = handoffMessage(
                "message-unauthorized-p2-08-" + index, run.runId(),
                collector.decision.instance(), verifier.decision.instance(), rootDelegationId,
                Set.of("admin"), scope("write"));
        AgentMessageService.SendResult denied = fixture.messages.send(unauthorized);
        assertEquals(AgentMessageService.Outcome.REJECTED, denied.outcome());
        assertEquals("DELEGATION_CAPABILITY_MISSING", denied.reasonCode());

        AgentMessageEnvelope handoff = handoffMessage(
                "message-handoff-p2-08-" + index, run.runId(),
                collector.decision.instance(), verifier.decision.instance(), rootDelegationId,
                Set.of(CAP_VERIFY.value()), scope("write"));
        assertEquals(AgentMessageService.Outcome.SENT, fixture.messages.send(handoff).outcome());

        Path artifactPath = fixture.resourceRoot.resolve("collector-" + index + ".json");
        byte[] artifactBytes = ("{\"run\":\"" + run.runId().value()
                + "\",\"status\":\"collected\"}").getBytes(StandardCharsets.UTF_8);
        Files.write(artifactPath, artifactBytes);
        StableId artifactId = new StableId("artifact-p2-08-" + index);
        ArtifactMetadata artifact = new ArtifactMetadata(
                artifactId, ORG, run.runId(), collector.decision.instance().agentInstanceId(),
                collector.decision.registration().executorId(), "application/json", SchemaVersion.V1_0,
                "resource://" + SPACE.value() + "/" + artifactPath.getFileName(),
                sha256(artifactBytes), artifactBytes.length, NOW, List.of());
        ArtifactEvidenceApplicationService.ArtifactResult artifactResult =
                fixture.evidence.createArtifact(artifact);
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED, artifactResult.outcome());
        assertEquals(artifactId, artifactResult.value().metadata().artifactId());

        String memoryKey = "artifact-memory-" + run.runId().value();
        assertTrue(fixture.memory.store(collector.decision.instance().agentInstanceId().value(),
                MemoryRecord.atomic(memoryKey, "artifact " + artifactId.value(), "collector-p2-08",
                        NOW.toEpochMilli(), 1.0, MemoryDomain.AGENT)));

        AdapterExecutionService.ExecuteCommand command = new AdapterExecutionService.ExecuteCommand(
                ORG, run.runId(), NODE_VERIFIER, new StableId("execute-p2-08-" + index),
                Map.of("planVersion", "1", "resource", "approved-result"),
                new AgentAdapter.Budget(60_000, 1, 64_000), Set.of("write"),
                Duration.ofMinutes(5), NOW, verifier.decision.instance().agentInstanceId(),
                childDelegationId, "coordinator");
        AdapterExecutionService.ExecutionResult waiting = fixture.execution.execute(command);
        assertEquals("WAITING_APPROVAL", waiting.status(), waiting.code() + ":" + waiting.message());
        assertNotNull(waiting.decisionId());
        assertEquals(ApprovalStatus.WAITING,
                fixture.approvals.findRequest(waiting.decisionId()).orElseThrow().status());

        assertEquals(com.ouisani.aios.core.controlplane.application.ApprovalService.Outcome.ALLOWED_ONCE,
                fixture.approvals.decide(new com.ouisani.aios.core.controlplane.application.ApprovalService.DecisionCommand(
                        waiting.decisionId(), ORG, run.runId(), verifier.decision.instance().agentInstanceId(),
                        fixture.http.action(run.runId()).actionDigest(), "ALLOW_ONCE",
                        "separation-of-duties coordinator approval", true,
                        "human-coordinator-p2-08", "coordinator")).outcome());
        AdapterExecutionService.ExecutionResult completed = fixture.execution.continueAfterApproval(
                new AdapterExecutionService.ApprovalCommand(waiting.decisionId(), ORG, run.runId(),
                        verifier.decision.instance().agentInstanceId(),
                        fixture.http.action(run.runId()).actionDigest()));
        assertEquals("COMPLETED", completed.status(),
                completed.code() + ":" + completed.message());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED.name(), completed.adapterStatus());
        assertEquals(1, fixture.http.resultCallsFor(run.runId()));

        AdapterExecutionService.ExecutionResult duplicate = fixture.execution.execute(command);
        assertTrue(duplicate.idempotent());
        assertEquals(1, fixture.http.resultCallsFor(run.runId()),
                "repeating the same command must not repeat the side-effect leaf");

        AgentMessageEnvelope result = resultMessage(
                "message-result-p2-08-" + index, run.runId(), verifier.decision.instance(),
                coordinator.decision.instance(), childDelegationId, artifactId);
        assertEquals(AgentMessageService.Outcome.SENT, fixture.messages.send(result).outcome());
        assertEquals(AgentMessageService.Outcome.DUPLICATE, fixture.messages.send(result).outcome());

        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-p2-08-" + index), ORG, run.runId(), artifactId,
                verifier.decision.decisionId(), childDelegationId, waiting.decisionId(),
                waiting.decisionId(), fixture.http.action(run.runId()).actionId(), null, null,
                "P2_08_ARTIFACT_RESULT", "collector artifact accepted after separated approval",
                NOW, EvidenceStatus.VERIFIED, null, completed.resultId());
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED,
                fixture.evidence.recordEvidence(evidence).outcome());

        return new RunTrace(run, coordinator.decision, collector.decision,
                verifier.decision, rootDelegationId, childDelegationId, artifactId, completed);
    }

    private Fixture fixture() throws Exception {
        Path databasePath = tempDir.resolve("p2-08.sqlite3");
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(databasePath));
        MutableClock clock = new MutableClock(NOW);
        RecordingDomainPublisher events = new RecordingDomainPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, events, clock);
        List<CapabilityDescriptor> builtinCapabilities = List.of(
                capability(CAP_COORDINATE, "coordinate", Set.of("coordinate"), GovernanceLevel.GOVERNED),
                capability(CAP_COLLECT, "collect", Set.of("collect"), GovernanceLevel.GOVERNED),
                capability(CAP_VERIFY, "verify", Set.of("verify"), GovernanceLevel.GOVERNED));
        List<CapabilityDescriptor> httpCapabilities = List.of(
                capability(CAP_COLLECT, "collect", Set.of("collect"), GovernanceLevel.MANAGED),
                capability(CAP_VERIFY, "verify", Set.of("verify"), GovernanceLevel.MANAGED));
        register(registry, EXECUTOR_BUILTIN, "builtin-fake", GovernanceLevel.GOVERNED,
                builtinCapabilities, "register-builtin-p2-08");
        register(registry, EXECUTOR_HTTP, "http-fake", GovernanceLevel.MANAGED,
                httpCapabilities, "register-http-p2-08");

        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, events, clock);
        organizations.createOrganization(new Organization(ORG, "P2-08 Organization",
                OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE_COORDINATOR, ORG, "Coordinator",
                "coordinates the fixed plan", List.of(requirement(CAP_COORDINATE, "coordinate"))));
        organizations.createRole(new RoleDefinition(ROLE_COLLECTOR, ORG, "Collector",
                "collects the local artifact", List.of(requirement(CAP_COLLECT, "collect"))));
        organizations.createRole(new RoleDefinition(ROLE_VERIFIER, ORG, "Verifier",
                "verifies and submits the high-risk result", List.of(requirement(CAP_VERIFY, "verify"))));
        organizations.createProfile(new AgentProfile(PROFILE_COORDINATOR, ORG, ROLE_COORDINATOR,
                "Coordinator profile", "fixed coordinator", "memory:run", true));
        organizations.createProfile(new AgentProfile(PROFILE_COLLECTOR, ORG, ROLE_COLLECTOR,
                "Collector profile", "fixed collector", "memory:run", true));
        organizations.createProfile(new AgentProfile(PROFILE_VERIFIER, ORG, ROLE_VERIFIER,
                "Verifier profile", "fixed verifier", "memory:run", true));
        Instant validFrom = NOW.minusSeconds(1);
        Instant validTo = NOW.plus(Duration.ofHours(1));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-coordinator-p2-08"), ORG, PROFILE_COORDINATOR,
                EXECUTOR_BUILTIN, 0, validFrom, validTo));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-collector-builtin-p2-08"), ORG, PROFILE_COLLECTOR,
                EXECUTOR_BUILTIN, 0, validFrom, validTo));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-collector-http-p2-08"), ORG, PROFILE_COLLECTOR,
                EXECUTOR_HTTP, 1, validFrom, validTo));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-verifier-http-p2-08"), ORG, PROFILE_VERIFIER,
                EXECUTOR_HTTP, 0, validFrom, validTo));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-verifier-builtin-p2-08"), ORG, PROFILE_VERIFIER,
                EXECUTOR_BUILTIN, 1, validFrom, validTo));

        Path resourceRoot = tempDir.resolve("resource-space");
        Files.createDirectories(resourceRoot);
        ResourceSpace space = new ResourceSpace(SPACE, ORG, "file", resourceRoot.toString(),
                false, true, List.of(), null, "retain-p2-08-test-only");
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        resources.createResourceSpace(space);
        PolicySetRef policyRef = new PolicySetRef(POLICY, 1);
        resources.createPolicySet(new PolicySet(policyRef, ORG,
                Set.of("read", "write"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING_COORDINATOR, ORG, policyRef,
                PROFILE_COORDINATOR, null));
        resources.bindPolicy(new PolicyBinding(BINDING_COLLECTOR, ORG, policyRef,
                PROFILE_COLLECTOR, null));
        resources.bindPolicy(new PolicyBinding(BINDING_VERIFIER, ORG, policyRef,
                PROFILE_VERIFIER, null));

        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, events, clock);
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, policyRef,
                "collect and verify a non-code local result", List.of("application/json"),
                List.of("handoff accepted", "artifact verified", "approval consumed")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE, List.of(
                new PlanNode(NODE_COORDINATOR, "coordinate", "coordinate fixed plan", List.of()),
                new PlanNode(NODE_COLLECTOR, "collect", "collect result artifact", List.of(NODE_COORDINATOR)),
                new PlanNode(NODE_VERIFIER, "verify", "verify result with approval", List.of(NODE_COLLECTOR)))));
        missions.confirmPlan(MISSION, 1);

        OrganizationVersionApplicationService versions = new OrganizationVersionApplicationService(
                database, organizations, events, clock);
        OrganizationVersion organizationVersion = versions.ensurePublishedVersion(ORG).value();

        AtomicInteger sideEffects = new AtomicInteger();
        ScriptedAdapter builtin = new BuiltinFakeAdapter(EXECUTOR_BUILTIN, "builtin-fake",
                builtinCapabilities, GovernanceLevel.GOVERNED, CAP_VERIFY, false, sideEffects);
        ScriptedAdapter http = new HttpFakeAdapter(EXECUTOR_HTTP, "http-fake",
                httpCapabilities, GovernanceLevel.MANAGED, CAP_VERIFY, true, sideEffects);
        DelegationLeaseService delegations = new DelegationLeaseService(database, clock);
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, metadata -> ArtifactContentVerifier.Verification.verifiedResult(), clock);
        RecordingMessagePublisher messagePublisher = new RecordingMessagePublisher();
        AgentMessageService messages = new AgentMessageService(database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                new ArtifactEvidenceAgentMessageReferenceAuthorizer(evidence,
                        (organizationId, runId, memoryId) ->
                                new ArtifactEvidenceAgentMessageReferenceAuthorizer.MemoryReferenceAuthorizer.Decision(
                                        ArtifactEvidenceAgentMessageReferenceAuthorizer.MemoryReferenceAuthorizer.Outcome.DENIED,
                                        "MEMORY_REFERENCE_NOT_USED_IN_FIXTURE")),
                messagePublisher, clock);
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions,
                resources, events, clock);
        RunApplicationService runs = new RunApplicationService(router,
                executorId -> executorId.equals(EXECUTOR_BUILTIN)
                        ? Optional.of(builtin) : executorId.equals(EXECUTOR_HTTP)
                        ? Optional.of(http) : Optional.empty(),
                new SqliteRunControlJournal(database), events, clock);
        ApprovalService approvals = new ApprovalService(database, clock, Duration.ofMinutes(5));
        AdapterExecutionService execution = new AdapterExecutionService(runs,
                executorId -> executorId.equals(EXECUTOR_BUILTIN)
                        ? Optional.of(builtin) : executorId.equals(EXECUTOR_HTTP)
                        ? Optional.of(http) : Optional.empty(),
                approvals, evidence, delegations, new UsageFactRepository(database), clock);
        SqliteMemoryProvider memory = new SqliteMemoryProvider(databasePath);
        OrganizationOperationsQueryService operations = new OrganizationOperationsQueryService(
                database, clock);
        return new Fixture(database, databasePath, clock, resourceRoot, space, policyRef,
                organizationVersion, registry, missions, runs, delegations, approvals,
                execution, evidence, messages, memory, operations, builtin, http);
    }

    private static RouteBundle route(Fixture fixture, StableId runId, int index, StableId nodeId,
                                     StableId profileId, StableId bindingId, StableId roleId,
                                     StableId capabilityId, String resourceOperation,
                                     String capabilityOperation) {
        ExecutorRouter.RouteRequest request = request(fixture, runId, index, nodeId, profileId,
                bindingId, roleId, capabilityId, resourceOperation, capabilityOperation);
        RunApplicationService.RouteControlResult routed = fixture.runs.route(request);
        assertEquals(RunApplicationService.Outcome.ACCEPTED, routed.outcome(),
                routed.reasonCode() + ":" + routed.message());
        return new RouteBundle(request, routed.decision());
    }

    private static ExecutorRouter.RouteRequest request(Fixture fixture, StableId runId, int index,
                                                        StableId nodeId, StableId profileId,
                                                        StableId bindingId, StableId roleId,
                                                        StableId capabilityId,
                                                        String resourceOperation,
                                                        String capabilityOperation) {
        String key = nodeId.value() + "-" + index;
        return new ExecutorRouter.RouteRequest(
                new StableId("route-" + key), ORG, MISSION,
                runId,
                nodeId, profileId, new StableId("instance-" + key),
                new StableId("assignment-lease-" + key), new StableId("policy-lease-" + key),
                bindingId, SPACE, fixture.policyRef, resourceOperation, SchemaVersion.V1_0,
                List.of(requirement(capabilityId, capabilityOperation)), Duration.ofMinutes(5),
                "trace-" + key, NOW, Duration.ofHours(1), roleId);
    }

    private static void markSucceeded(RunApplicationService runs,
                                      ExecutorRouter.RouteDecision decision) {
        RunApplicationService.NodeIdentity identity = new RunApplicationService.NodeIdentity(
                ORG, decision.request().runId(), decision.request().nodeId(),
                decision.instance().agentInstanceId(), decision.assignmentLease().leaseId(),
                decision.policyLease().leaseId());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                runs.markStarted(identity).outcome());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                runs.recordOutcome(new RunApplicationService.NodeOutcomeCommand(
                        ORG, decision.request().runId(), decision.request().nodeId(), identity,
                        RunApplicationService.NodeOutcome.SUCCEEDED, "FAKE_NODE_COMPLETE", null,
                        NOW)).outcome());
    }

    private static AgentMessageEnvelope handoffMessage(String id, StableId runId,
                                                        AgentInstanceRef from,
                                                        AgentInstanceRef to,
                                                        StableId delegationId,
                                                        Set<String> capabilities,
                                                        DelegationResourceScope scope) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(id), ORG, runId, PLAN,
                from.agentInstanceId(), null, to.agentInstanceId(), AgentMessageType.TASK_HANDOFF,
                null, new StableId("correlation-" + id), 1, NOW, TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("verifier must return a structured result", List.of(),
                        capabilities, scope, NOW.plus(Duration.ofMinutes(5))), List.of(), List.of(), delegationId);
    }

    private static AgentMessageEnvelope resultMessage(String id, StableId envelopeRunId,
                                                       AgentInstanceRef verifier,
                                                       AgentInstanceRef coordinator,
                                                       StableId delegationId, StableId artifactId) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(id), ORG,
                envelopeRunId, PLAN, verifier.agentInstanceId(), null,
                coordinator.agentInstanceId(),
                AgentMessageType.RESULT, null, new StableId("correlation-" + id), 1, NOW,
                ResultPayload.TYPE, new ResultPayload("SUCCEEDED", "artifact verified",
                        List.of(artifactId), List.of()), List.of(artifactId), List.of(), delegationId);
    }

    private static DelegationResourceScope scope(String... grants) {
        return new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of(grants));
    }

    private static CapabilityDescriptor capability(StableId id, String name,
                                                   Set<String> operations,
                                                   GovernanceLevel governance) {
        return new CapabilityDescriptor(id, name, SchemaVersion.V1_0, operations, governance);
    }

    private static CapabilityRequirement requirement(StableId id, String operation) {
        return new CapabilityRequirement(id, SchemaVersion.V1_0, Set.of(operation),
                GovernanceLevel.MANAGED);
    }

    private static void register(ExecutorRegistry registry, StableId id, String adapterType,
                                 GovernanceLevel governance, List<CapabilityDescriptor> capabilities,
                                 String idempotencyKey) {
        assertTrue(registry.register(new ExecutorRegistry.RegistrationRequest(id, adapterType,
                SchemaVersion.V1_0, governance, capabilities, idempotencyKey)).accepted());
        assertEquals(ExecutorRegistry.Outcome.UPDATED,
                registry.heartbeat(new ExecutorRegistry.HealthUpdate(id, 1_000,
                        ExecutorStatus.AVAILABLE, "p2_08_ready")).outcome());
    }

    private static String sha256(byte[] bytes) throws Exception {
        return "sha256:" + java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private record Fixture(SqliteConnectionFactory database, Path databasePath,
                           MutableClock clock, Path resourceRoot, ResourceSpace resourceSpace,
                           PolicySetRef policyRef, OrganizationVersion organizationVersion,
                           ExecutorRegistry registry, MissionApplicationService missions,
                           RunApplicationService runs, DelegationLeaseService delegations,
                           com.ouisani.aios.core.controlplane.application.ApprovalService approvals,
                           AdapterExecutionService execution,
                           ArtifactEvidenceApplicationService evidence,
                           AgentMessageService messages, SqliteMemoryProvider memory,
                           OrganizationOperationsQueryService operations,
                           ScriptedAdapter builtin, ScriptedAdapter http) {
    }

    private record RouteBundle(ExecutorRouter.RouteRequest request,
                               ExecutorRouter.RouteDecision decision) {}

    private record RunTrace(RunRecord run, ExecutorRouter.RouteDecision coordinator,
                            ExecutorRouter.RouteDecision collector,
                            ExecutorRouter.RouteDecision verifier,
                            StableId rootDelegation, StableId childDelegation,
                            StableId artifactId,
                            AdapterExecutionService.ExecutionResult executionResult) {}

    private static final class RecordingDomainPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new ArrayList<>();

        @Override
        public DomainEventPublisher.PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "p2_08_test");
        }
    }

    private static final class RecordingMessagePublisher implements AgentMessagePublisher {
        private final List<AgentMessageEnvelope> messages = new ArrayList<>();

        @Override
        public AgentMessagePublisher.PublishResult publish(AgentMessageEnvelope message) {
            messages.add(message);
            return new AgentMessagePublisher.PublishResult(
                    AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(), "p2_08_test");
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static final class BuiltinFakeAdapter extends ScriptedAdapter {
        private BuiltinFakeAdapter(StableId executorId, String adapterType,
                                   List<CapabilityDescriptor> capabilities,
                                   GovernanceLevel governance, StableId actionCapability,
                                   boolean highRisk, AtomicInteger sideEffects) {
            super(executorId, adapterType, capabilities, governance, actionCapability,
                    highRisk, sideEffects);
        }
    }

    private static final class HttpFakeAdapter extends ScriptedAdapter {
        private HttpFakeAdapter(StableId executorId, String adapterType,
                                List<CapabilityDescriptor> capabilities,
                                GovernanceLevel governance, StableId actionCapability,
                                boolean highRisk, AtomicInteger sideEffects) {
            super(executorId, adapterType, capabilities, governance, actionCapability,
                    highRisk, sideEffects);
        }
    }

    private static class ScriptedAdapter implements AgentAdapter {
        private final StableId executorId;
        private final AdapterDescription description;
        private final StableId actionCapability;
        private final boolean highRisk;
        private final AtomicInteger sideEffects;
        private final AtomicInteger startCalls = new AtomicInteger();
        private final AtomicInteger resultCallCount = new AtomicInteger();
        private final Map<StableId, StartRequest> starts = new LinkedHashMap<>();
        private final Map<StableId, AdapterEvent> actionEvents = new LinkedHashMap<>();
        private final Map<StableId, AdapterResult> results = new LinkedHashMap<>();
        private final Map<StableId, Integer> resultCalls = new LinkedHashMap<>();

        private static String actionDigest(String runId) {
            try {
                return sha256(("p2-08-action|" + runId).getBytes(StandardCharsets.UTF_8));
            } catch (Exception failure) {
                throw new IllegalStateException("could not create fake action digest", failure);
            }
        }

        protected ScriptedAdapter(StableId executorId, String adapterType,
                                  List<CapabilityDescriptor> capabilities,
                                  GovernanceLevel governance, StableId actionCapability,
                                  boolean highRisk, AtomicInteger sideEffects) {
            this.executorId = executorId;
            this.actionCapability = actionCapability;
            this.highRisk = highRisk;
            this.sideEffects = sideEffects;
            this.description = new AdapterDescription(executorId, adapterType, SchemaVersion.V1_0,
                    capabilities, EnumSet.of(CapabilityFlag.EVENTS, CapabilityFlag.CANCEL),
                    new AdapterLimits(8, 64, 60_000), governance);
        }

        @Override
        public AdapterDescription describe() {
            return description;
        }

        @Override
        public AdapterHealth health(Instant observedAt) {
            return new AdapterHealth(HealthState.AVAILABLE, 0.1, observedAt, "p2_08_fake_ready");
        }

        @Override
        public StartResult start(StartRequest request) {
            StartRequest previous = starts.get(request.idempotencyKey());
            if (previous != null) {
                return previous.equals(request)
                        ? new StartResult(OperationStatus.ALREADY_DONE, request.runId(),
                        AdapterRunState.RUNNING, null)
                        : new StartResult(OperationStatus.CONFLICT, request.runId(),
                        AdapterRunState.REJECTED,
                        new StructuredError("IDEMPOTENCY_CONFLICT", "start key reused", false, Map.of()));
            }
            if (!request.lease().isValidAt(request.requestedAt())
                    || !executorId.equals(request.assignment().executorId())
                    || !executorId.equals(request.agentInstance().executorId())) {
                return new StartResult(OperationStatus.REJECTED, request.runId(),
                        AdapterRunState.REJECTED,
                        new StructuredError("START_SCOPE_DENIED", "fake adapter scope rejected", false, Map.of()));
            }
            starts.put(request.idempotencyKey(), request);
            startCalls.incrementAndGet();
            if (highRisk) {
                StableId actionId = new StableId("action-p2-08-" + request.runId().value());
                ActionRequest action = new ActionRequest(actionId, request.idempotencyKey(),
                        actionCapability, "write", actionDigest(request.runId().value()),
                        Map.of("readOnly", "false", "resourceTarget", "approved-result"));
                actionEvents.put(request.runId(), event(request, action));
            }
            results.put(request.runId(), new AdapterResult(request.runId(),
                    ResultStatus.SUCCEEDED, "fake verified result", List.of(), List.of(), null,
                    new UsageReport(11, 7, new java.math.BigDecimal("0.0025"), "USD"),
                    new BudgetReport(1, 3, "actions")));
            return new StartResult(OperationStatus.ACCEPTED, request.runId(),
                    AdapterRunState.RUNNING, null);
        }

        @Override
        public List<AdapterEvent> events(EventCursor cursor) {
            return actionEvents.values().stream()
                    .filter(value -> value.cursor().sequence() > cursor.sequence()).toList();
        }

        @Override
        public CancelResult cancel(CancelRequest request) {
            return new CancelResult(OperationStatus.CONFIRMED, request.runId(), true, null);
        }

        @Override
        public OperationResult checkpoint(CheckpointRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(), request.checkpointId(),
                    new StructuredError("UNSUPPORTED_CAPABILITY", "fake adapter does not checkpoint", false, Map.of()));
        }

        @Override
        public OperationResult resume(ResumeRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(), request.checkpointId(),
                    new StructuredError("UNSUPPORTED_CAPABILITY", "fake adapter does not resume", false, Map.of()));
        }

        @Override
        public AdapterResult result(StableId runId) {
            resultCallCount.incrementAndGet();
            int count = resultCalls.merge(runId, 1, Integer::sum);
            if (count == 1 && highRisk) sideEffects.incrementAndGet();
            return results.getOrDefault(runId, new AdapterResult(runId, ResultStatus.REJECTED,
                    "run not started", List.of(), List.of(),
                    new StructuredError("RUN_NOT_FOUND", "run not started", false, Map.of())));
        }

        private int resultCallsFor(StableId runId) {
            return resultCalls.getOrDefault(runId, 0);
        }

        private ResultStatus resultStatus(StableId runId) {
            AdapterResult result = results.get(runId);
            return result == null ? null : result.status();
        }

        private ActionRequest action(StableId runId) {
            return actionEvents.get(runId).actionRequest();
        }

        private AdapterEvent event(StartRequest request, ActionRequest action) {
            EventEnvelope envelope = new EventEnvelope(SchemaVersion.V1_0,
                    new StableId("event-p2-08-" + request.runId().value()),
                    ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS, 1, request.requestedAt(),
                    "trace-p2-08-" + request.runId().value(),
                    new EventPayload.Data("FAKE_ADAPTER_ACTION", Map.of(
                            "operation", action.operation(), "actionDigest", action.actionDigest())),
                    request.assignment().organizationId(), executorId,
                    request.agentInstance().agentProfileId(), request.agentInstance().agentInstanceId(),
                    request.resourceScope().resourceSpace().resourceSpaceId(), MISSION,
                    request.runId(), request.assignment().assignmentId(),
                    request.resourceScope().policySet().policySetId());
            return new AdapterEvent(new EventCursor(1, envelope.eventId().value()), envelope,
                    AdapterRunState.RUNNING, "fake structured action", action);
        }
    }
}
