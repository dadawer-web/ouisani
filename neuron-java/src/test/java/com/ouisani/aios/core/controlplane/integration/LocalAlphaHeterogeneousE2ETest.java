package com.ouisani.aios.core.controlplane.integration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterOperationLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionService;
import com.ouisani.aios.core.controlplane.application.ArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.LocalArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.application.SqliteRunControlJournal;
import com.ouisani.aios.core.controlplane.application.UsageFactRepository;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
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
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyDecision;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.memory.providers.MemoryDomain;
import com.ouisani.aios.core.memory.providers.MemoryRecord;
import com.ouisani.aios.core.memory.providers.SqliteMemoryProvider;
import com.ouisani.aios.core.network.EventBus;
import com.ouisani.aios.core.permission.SafetyCheckResult;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.tool.QueryEngine;
import com.ouisani.aios.core.tool.QueryEngineEventListener;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline Local Alpha rehearsal.  It deliberately uses the two real Preview
 * adapters, but replaces only the model and remote transport with local
 * fixtures.  No public network, user data root, or real provider is touched.
 */
class LocalAlphaHeterogeneousE2ETest {

    private static final StableId ORG = new StableId("org-p1-13");
    private static final StableId ROLE_READER = new StableId("role-reader-p1-13");
    private static final StableId ROLE_WRITER = new StableId("role-writer-p1-13");
    private static final StableId PROFILE_READER = new StableId("profile-reader-p1-13");
    private static final StableId PROFILE_WRITER = new StableId("profile-writer-p1-13");
    private static final StableId EXECUTOR_BUILTIN = new StableId("executor-builtin-p1-13");
    private static final StableId EXECUTOR_HTTP = new StableId("executor-http-p1-13");
    private static final StableId CAP_READ = new StableId("cap-read-p1-13");
    private static final StableId CAP_WRITE = new StableId("cap-write-p1-13");
    private static final StableId SPACE = new StableId("space-p1-13");
    private static final StableId POLICY_DEFAULT = new StableId("policy-default-p1-13");
    private static final StableId BINDING_READER = new StableId("binding-reader-p1-13");
    private static final StableId BINDING_WRITER = new StableId("binding-writer-p1-13");
    private static final StableId MISSION = new StableId("mission-p1-13");
    private static final StableId NODE_READ = new StableId("node-read-p1-13");
    private static final StableId NODE_HTTP = new StableId("node-http-p1-13");
    private static final StableId NODE_REASSIGN = new StableId("node-reassign-p1-13");

    @TempDir
    Path tempDir;

    private final List<AutoCloseable> resources = new ArrayList<>();

    @AfterEach
    void closeFixtures() throws Exception {
        for (int i = resources.size() - 1; i >= 0; i--) resources.get(i).close();
        resources.clear();
    }

    @Test
    void localAlphaRunsHeterogeneousExecutorsAndPersistsTraceableFacts() throws Exception {
        Fixture fixture = fixture();

        assertEquals(GovernanceLevel.GOVERNED, fixture.builtin.describe().governanceLevel());
        assertEquals(GovernanceLevel.MANAGED, fixture.http.describe().governanceLevel());
        assertTrue(fixture.builtin.describe().capabilities().stream()
                .anyMatch(capability -> capability.capabilityId().equals(CAP_READ)));
        assertTrue(fixture.http.describe().capabilities().stream()
                .anyMatch(capability -> capability.capabilityId().equals(CAP_WRITE)));
        assertEquals(AgentAdapter.HealthState.AVAILABLE,
                fixture.builtin.health(fixture.now).state());
        assertEquals(AgentAdapter.HealthState.AVAILABLE,
                fixture.http.health(fixture.now).state());

        RunRecord run = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-alpha")).value();
        RunApplicationService controls = controls(fixture, run);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.registerRun(new RunApplicationService.RunRegistration(
                        ORG, MISSION, run.runId(), SPACE, POLICY_DEFAULT,
                        "trace-p1-13", fixture.now, List.of(NODE_READ, NODE_HTTP, NODE_REASSIGN))).outcome());

        ExecutorRouter.RouteRequest readRequest = routeRequest(fixture,
                "route-read", run.runId(), NODE_READ, PROFILE_READER, BINDING_READER,
                CAP_READ, "read");
        RunApplicationService.RouteControlResult readRoute = controls.route(readRequest);
        assertEquals(RunApplicationService.Outcome.ACCEPTED, readRoute.outcome());
        assertEquals(EXECUTOR_BUILTIN, readRoute.decision().registration().executorId());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.markStarted(identity(readRoute.decision())).outcome());

        AgentAdapter.StartResult builtinStarted = fixture.builtin.start(
                startRequest(readRoute.decision(), "builtin-start"));
        assertTrue(builtinStarted.accepted());
        AgentAdapter.AdapterResult builtinResult = await(fixture.builtin, run.runId());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED, builtinResult.status());
        assertTrue(fixture.builtin.events(run.runId(), AgentAdapter.EventCursor.initial()).stream()
                .anyMatch(event -> event.envelope().type() == ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS));
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.recordOutcome(outcome(readRoute.decision(),
                        RunApplicationService.NodeOutcome.SUCCEEDED, "BUILTIN_READ_COMPLETE")).outcome());

        ExecutorRouter.RouteRequest httpRequest = routeRequest(fixture,
                "route-http", run.runId(), NODE_HTTP, PROFILE_WRITER, BINDING_WRITER,
                CAP_WRITE, "read", "write");
        RunApplicationService.RouteControlResult httpRoute = controls.route(httpRequest);
        assertEquals(RunApplicationService.Outcome.ACCEPTED, httpRoute.outcome());
        assertEquals(EXECUTOR_HTTP, httpRoute.decision().registration().executorId());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.markStarted(identity(httpRoute.decision())).outcome());

        ActionEnvelope allowedEnvelope = allowedEnvelope(run.runId(),
                httpRoute.decision().instance());
        fixture.stub.actionDigest = allowedEnvelope.actionDigest();
        AgentAdapter.StartResult httpStarted = fixture.http.start(
                startRequest(httpRoute.decision(), "http-start"));
        assertTrue(httpStarted.accepted());
        List<AgentAdapter.AdapterEvent> httpEvents = fixture.http.events(
                run.runId(), AgentAdapter.EventCursor.initial());
        AgentAdapter.ActionRequest action = httpEvents.stream()
                .map(AgentAdapter.AdapterEvent::actionRequest)
                .filter(value -> value != null).findFirst().orElseThrow();
        assertEquals(CAP_WRITE, action.capabilityId());
        assertEquals(allowedEnvelope.actionDigest(), action.actionDigest());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.bindAction(new RunApplicationService.ActionBinding(
                        ORG, run.runId(), NODE_HTTP, identity(httpRoute.decision()),
                        action.actionDigest())).outcome());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.validateApproval(new RunApplicationService.ApprovalCheckRequest(
                        ORG, run.runId(), NODE_HTTP, identity(httpRoute.decision()),
                        action.actionDigest(), fixture.now)).outcome());

        // The negative path uses the actual GovernedToolExecutor without an
        // EventBus subscriber.  No approval means no leaf call.
        AtomicInteger sideEffects = new AtomicInteger();
        Tool<ToolInput> writeTool = writeTool(sideEffects);
        GovernedToolExecutor governed = new GovernedToolExecutor(ActionGate.instance());
        ActionEnvelope deniedEnvelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-p1-13", run.runId().value(), "trace-p1-13",
                httpRoute.decision().instance().agentInstanceId().value(), null,
                null, "node-http-denied-p1-13", 1, writeTool.name(), "write", "alpha-resource",
                "{\"path\":\"approved.txt\",\"content\":\"denied\"}");
        GovernedToolExecutor.ExecutionResult denied = governed.execute(deniedEnvelope,
                writeTool, () -> "{\"path\":\"approved.txt\",\"content\":\"denied\"}",
                new com.ouisani.aios.core.tool.ToolContext(
                        httpRoute.decision().instance().agentInstanceId().value(), null,
                        fixture.resourceRoot.toString()), new com.ouisani.aios.core.permission.PermissionChecker());
        assertFalse(denied.success());
        assertEquals(0, sideEffects.get(), "DENY must not reach the side-effect leaf");

        ApprovalService approvals = new ApprovalService(fixture.database,
                fixture.clock, Duration.ofMinutes(5));
        StableId decisionId = new StableId("decision-alpha-allow");
        ApprovalService.RequestCommand approvalRequest = approvalRequest(
                decisionId, run.runId(), httpRoute.decision().instance(), action,
                allowedEnvelope.actionDigest());
        assertEquals(ApprovalService.Outcome.CREATED, approvals.request(approvalRequest).outcome());
        assertEquals(com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus.WAITING,
                approvals.findRequest(decisionId).orElseThrow().status());
        assertEquals(ApprovalService.Outcome.ALLOWED_ONCE, approvals.decide(
                new ApprovalService.DecisionCommand(decisionId, ORG, run.runId(),
                        httpRoute.decision().instance().agentInstanceId(),
                        allowedEnvelope.actionDigest(), "ALLOW_ONCE", "alpha human approval", true)).outcome());
        assertEquals(com.ouisani.aios.core.controlplane.application.PolicyDecisionRepository.ConsumeOutcome.ALLOWED,
                approvals.consume(consumeCommand(decisionId, run.runId(),
                        httpRoute.decision().instance(), action, allowedEnvelope.actionDigest())).outcome());
        assertEquals(com.ouisani.aios.core.controlplane.application.PolicyDecisionRepository.ConsumeOutcome.DENIED,
                approvals.consume(consumeCommand(decisionId, run.runId(),
                        httpRoute.decision().instance(), action, allowedEnvelope.actionDigest())).outcome());

        Consumer<String> approvalConsumer = payload -> {
            JsonObject value = JsonParser.parseString(payload).getAsJsonObject();
            String payloadDigest = value.get("actionDigest").getAsString();
            com.ouisani.aios.core.permission.ToolPermissionChannel.respond(
                    value.get("requestId").getAsString(),
                    com.ouisani.aios.core.permission.ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE,
                    payloadDigest);
        };
        EventBus.instance().subscribe(
                com.ouisani.aios.core.permission.ToolPermissionChannel.CHANNEL, approvalConsumer);
        try {
            ToolInput allowedInput = () -> "{\"path\":\"approved.txt\",\"content\":\"allowed\"}";
            GovernedToolExecutor.ExecutionResult allowed = governed.execute(allowedEnvelope,
                    writeTool, allowedInput,
                    new com.ouisani.aios.core.tool.ToolContext(
                            httpRoute.decision().instance().agentInstanceId().value(), null,
                            fixture.resourceRoot.toString()), new com.ouisani.aios.core.permission.PermissionChecker());
            assertTrue(allowed.success(), "governed allow failed: " + allowed.errorCode()
                    + "/" + allowed.errorMessage()
                    + "/" + (allowed.gateResult() == null ? "no-gate" : allowed.gateResult().reason()));
            GovernedToolExecutor.ExecutionResult duplicate = governed.execute(allowedEnvelope,
                    writeTool, allowedInput,
                    new com.ouisani.aios.core.tool.ToolContext(
                            httpRoute.decision().instance().agentInstanceId().value(), null,
                            fixture.resourceRoot.toString()), new com.ouisani.aios.core.permission.PermissionChecker());
            assertTrue(duplicate.duplicate());
            assertEquals(1, sideEffects.get(), "ALLOW_ONCE and process idempotency permit one leaf call");
        } finally {
            EventBus.instance().unsubscribe(
                    com.ouisani.aios.core.permission.ToolPermissionChannel.CHANNEL, approvalConsumer);
        }

        AgentAdapter.AdapterResult httpResult = fixture.http.result(run.runId());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED, httpResult.status(),
                httpResult.error() == null ? "" : httpResult.error().code());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.recordOutcome(outcome(httpRoute.decision(),
                        RunApplicationService.NodeOutcome.SUCCEEDED, "HTTP_REFERENCE_COMPLETE")).outcome());

        // Disable the first reader Executor.  A new command gets the HTTP
        // backup only when it is explicitly selected and still passes Router checks.
        ExecutorRouter.RouteRequest reassignRequest = routeRequest(fixture,
                "route-reassign-old", run.runId(), NODE_REASSIGN, PROFILE_READER,
                BINDING_READER, CAP_READ, "read");
        RunApplicationService.RouteControlResult oldRoute = controls.route(reassignRequest);
        assertEquals(RunApplicationService.Outcome.ACCEPTED, oldRoute.outcome());
        assertEquals(EXECUTOR_BUILTIN, oldRoute.decision().registration().executorId());
        assertEquals(ExecutorRegistry.Outcome.UPDATED,
                fixture.registry.quarantine(EXECUTOR_BUILTIN,
                        fixture.now.toEpochMilli() + 1, "manual_disable").outcome());
        ExecutorRouter.RouteRequest replacementRequest = routeRequest(fixture,
                "route-reassign-new", run.runId(), NODE_REASSIGN, PROFILE_READER,
                BINDING_READER, CAP_READ, "read");
        // The node is not started, so the manual selection is the safe branch.
        // The preferred HTTP id demonstrates the UI's explicit backup choice.
        RunApplicationService.RouteControlResult replacement = controls.manualReassign(
                new RunApplicationService.ManualReassignCommand(replacementRequest, EXECUTOR_HTTP));
        assertEquals(RunApplicationService.Outcome.ACCEPTED, replacement.outcome());
        assertEquals(EXECUTOR_HTTP, replacement.decision().registration().executorId());
        assertNotNull(oldRoute.decision());
        assertEquals(RunApplicationService.Outcome.REJECTED,
                controls.validateCallback(new RunApplicationService.CallbackCheckRequest(
                        ORG, run.runId(), NODE_REASSIGN,
                        oldRoute.decision().instance().agentInstanceId(),
                        oldRoute.decision().assignmentLease().leaseId(),
                        oldRoute.decision().policyLease().leaseId(), fixture.now)).outcome());

        // Non-code Artifact + memory facts are metadata-only and survive a new
        // repository/service composition against the same temporary SQLite file.
        Path artifactPath = fixture.resourceRoot.resolve("alpha-result.json");
        byte[] artifactBytes = "{\"result\":\"approved\"}".getBytes(StandardCharsets.UTF_8);
        Files.write(artifactPath, artifactBytes);
        PolicyLease readLease = httpRoute.decision().policyLease();
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                fixture.database, new FileArtifactContentVerifier(
                        new FileResourceConnector(fixture.resourceSpace, fixture.resourceRoot),
                        readLease, fixture.clock), fixture.clock);
        StableId artifactId = new StableId("artifact-alpha-result");
        ArtifactMetadata metadata = new ArtifactMetadata(artifactId, ORG, run.runId(),
                httpRoute.decision().instance().agentInstanceId(), EXECUTOR_HTTP,
                "application/json", SchemaVersion.V1_0, "resource://" + SPACE.value()
                        + "/alpha-result.json", sha256(artifactBytes), artifactBytes.length,
                fixture.now, List.of());
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED,
                evidence.createArtifact(metadata).outcome());
        EvidenceRecord evidenceRecord = new EvidenceRecord(
                new StableId("evidence-alpha-result"), ORG, run.runId(), artifactId,
                null, null, decisionId, decisionId, null, null, null,
                "LOCAL_ALPHA_RESULT", "agentInstance="
                        + httpRoute.decision().instance().agentInstanceId().value()
                        + ";executor=" + EXECUTOR_HTTP.value() + ";actionId="
                        + action.actionId().value() + ";digest=" + action.actionDigest()
                        + ";result=SUCCEEDED", fixture.now, EvidenceStatus.VERIFIED, null);
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED,
                evidence.recordEvidence(evidenceRecord).outcome());

        SqliteMemoryProvider memory = new SqliteMemoryProvider(fixture.databasePath);
        assertTrue(memory.store(httpRoute.decision().instance().agentInstanceId().value(),
                MemoryRecord.atomic("alpha-result", "approved result recorded", "local-alpha",
                        fixture.now.toEpochMilli(), 1.0, MemoryDomain.AGENT)));

        // A second fixed-plan Run proves restart visibility without any resume:
        // the only persisted control decision is PAUSED and no old adapter lease
        // or approval is consumed again.
        RunRecord restartRun = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-alpha-restart")).value();
        RunApplicationService restartControls = controls(fixture, restartRun);
        restartControls.registerRun(new RunApplicationService.RunRegistration(
                ORG, MISSION, restartRun.runId(), SPACE, POLICY_DEFAULT,
                "trace-alpha-restart", fixture.now));
        assertEquals(RunApplicationService.RunControlStatus.PAUSED,
                restartControls.pause(new RunApplicationService.PauseCommand(
                        ORG, restartRun.runId(), new StableId("pause-alpha-restart"),
                        "restart boundary", fixture.now, Duration.ofSeconds(1))).snapshot().status());

        RunRecord interruptedRun = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-alpha-interrupted")).value();
        RunApplicationService interruptedControls = controls(fixture, interruptedRun);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                interruptedControls.registerRun(new RunApplicationService.RunRegistration(
                        ORG, MISSION, interruptedRun.runId(), SPACE, POLICY_DEFAULT,
                        "trace-alpha-interrupted", fixture.now)).outcome());

        SqliteRunControlJournal restartBoundary = new SqliteRunControlJournal(fixture.database);
        restartBoundary.recoverAfterStartup();
        MissionApplicationService restartedMissions = new MissionApplicationService(
                fixture.database, fixture.organizations, fixture.resources,
                fixture.publisher, fixture.clock);
        assertTrue(restartedMissions.findMission(MISSION).isPresent());
        assertEquals(1, restartedMissions.findPlan(MISSION, 1).orElseThrow().version());
        assertTrue(restartedMissions.findRun(run.runId()).isPresent());
        assertEquals(RunStatus.PAUSED,
                restartedMissions.findRun(restartRun.runId()).orElseThrow().status());
        assertEquals(RunStatus.INTERRUPTED,
                restartedMissions.findRun(interruptedRun.runId()).orElseThrow().status());
        assertTrue(evidence.findArtifacts(ORG, run.runId()).stream()
                .anyMatch(value -> value.metadata().artifactId().equals(artifactId)));
        assertTrue(new ArtifactEvidenceApplicationService(fixture.database,
                metadata1 -> ArtifactContentVerifier.Verification.gap("NOT_RECHECKED"), fixture.clock)
                .findEvidenceForRun(ORG, run.runId()).stream()
                .anyMatch(value -> value.evidenceId().equals(evidenceRecord.evidenceId())));
        assertTrue(new SqliteRunControlJournal(fixture.database).events(ORG, restartRun.runId()).stream()
                .anyMatch(event -> event.payload().fields().containsValue("PAUSED")));
        assertTrue(new SqliteMemoryProvider(fixture.databasePath)
                .retrieve(httpRoute.decision().instance().agentInstanceId().value(), "approved")
                .contains("approved result"));
        assertEquals(1, fixture.stub.startCalls.get(),
                "restart rehearsal must not auto-resume a previous adapter run");
        assertEquals(com.ouisani.aios.core.controlplane.application.PolicyDecisionRepository.ConsumeOutcome.DENIED,
                approvals.consume(consumeCommand(decisionId, run.runId(),
                        httpRoute.decision().instance(), action, allowedEnvelope.actionDigest())).outcome());
        assertTrue(fixture.publisher.events.stream().anyMatch(event ->
                event.envelope().type() == ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED));
        assertTrue(fixture.publisher.events.stream().anyMatch(event ->
                event.envelope().type() == ControlPlaneEvent.Type.RUN_APPROVAL_DECIDED));
    }

    @Test
    void adapterExecutionWritesRealLineageReferencesThatCanBeQueriedBack() throws Exception {
        Fixture fixture = fixture();
        RunRecord run = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-adapter-evidence")).value();
        RunApplicationService controls = controls(fixture, run);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.registerRun(new RunApplicationService.RunRegistration(
                        ORG, MISSION, run.runId(), SPACE, POLICY_DEFAULT,
                        "trace-adapter-evidence", fixture.now)).outcome());

        ExecutorRouter.RouteRequest delegatorRequest = routeRequest(fixture,
                "route-evidence-delegator", run.runId(), NODE_REASSIGN, PROFILE_READER,
                BINDING_READER, CAP_READ, "read");
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.route(delegatorRequest).outcome());
        ExecutorRouter.RouteRequest executionRequest = routeRequest(fixture,
                "route-evidence-executor", run.runId(), NODE_HTTP, PROFILE_WRITER,
                BINDING_WRITER, CAP_WRITE, "read", "write");
        RunApplicationService.RouteControlResult route = controls.route(executionRequest);
        assertEquals(RunApplicationService.Outcome.ACCEPTED, route.outcome());

        AgentAdapter.ActionRequest previewAction = new AgentAdapter.ActionRequest(
                new StableId("action-http-evidence"), new StableId("action-key-http-evidence"),
                CAP_WRITE, "write",
                sha256("python-independent-evidence".getBytes(StandardCharsets.UTF_8)), Map.of(
                        "resourceTarget", "resource-space:" + SPACE.value(), "readOnly", "false"));
        fixture.stub.actionDigest = previewAction.actionDigest();

        DelegationLeaseService delegations = new DelegationLeaseService(fixture.database, fixture.clock);
        StableId delegationId = new StableId("delegation-adapter-evidence");
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        delegationId, ORG, run.runId(), null,
                        new StableId("instance-route-evidence-delegator"),
                        route.decision().instance().agentInstanceId(),
                        Set.of(CAP_WRITE.value()), new DelegationResourceScope(new ResourceSpaceRef(SPACE),
                                Set.of("write")), DelegationBudget.of(2),
                        fixture.now.minusSeconds(1), fixture.now.plusSeconds(300),
                        "adapter evidence regression")).outcome());

        AdapterExecutionService execution = new AdapterExecutionService(
                controls, id -> id.equals(EXECUTOR_HTTP)
                        ? java.util.Optional.of(fixture.http) : java.util.Optional.empty(),
                new ApprovalService(fixture.database, fixture.clock, Duration.ofMinutes(5)),
                new ArtifactEvidenceApplicationService(fixture.database), delegations,
                new UsageFactRepository(fixture.database),
                new ActionLedgerRepository(fixture.database, false),
                new AdapterOperationLedgerRepository(fixture.database), fixture.clock);
        AdapterExecutionService.ExecuteCommand command = new AdapterExecutionService.ExecuteCommand(
                ORG, run.runId(), NODE_HTTP, new StableId("execute-adapter-evidence"),
                Map.of("fixedPlan", "true"), new AgentAdapter.Budget(60_000, 2, 10_000),
                Set.of("write"), Duration.ofMinutes(5), fixture.now,
                route.decision().instance().agentInstanceId(), delegationId, "local-owner");
        AdapterExecutionService.ExecutionResult waiting = execution.execute(command);
        assertEquals("WAITING_APPROVAL", waiting.status(),
                waiting.code() + ":" + waiting.message());
        AgentAdapter.ActionRequest action = new AgentAdapter.ActionRequest(
                new StableId("action-http-p1-13"), new StableId("action-key-http-p1-13"),
                CAP_WRITE, "write", previewAction.actionDigest(),
                Map.of("path", "approved.txt"));

        ApprovalService approvals = new ApprovalService(fixture.database, fixture.clock,
                Duration.ofMinutes(5));
        assertEquals(ApprovalService.Outcome.ALLOWED_ONCE,
                approvals.decide(new ApprovalService.DecisionCommand(
                        waiting.decisionId(), ORG, run.runId(),
                        route.decision().instance().agentInstanceId(), action.actionDigest(),
                        "ALLOW_ONCE", "evidence regression approval", true,
                        "human:evidence-reviewer", "local-owner")).outcome());
        AdapterExecutionService.ExecutionResult completed = execution.continueAfterApproval(
                new AdapterExecutionService.ApprovalCommand(waiting.decisionId(), ORG,
                        run.runId(), route.decision().instance().agentInstanceId(),
                        action.actionDigest()));
        assertEquals("COMPLETED", completed.status(), completed.code() + ":" + completed.message());
        assertNotNull(completed.resultId());

        List<EvidenceRecord> evidence = new ArtifactEvidenceApplicationService(fixture.database)
                .findEvidenceForRun(ORG, run.runId());
        EvidenceRecord resultEvidence = evidence.stream()
                .filter(value -> completed.resultId().equals(value.resultId())
                        && value.routeDecisionId() != null)
                .findFirst().orElseThrow();
        assertEquals(route.decision().decisionId(), resultEvidence.routeDecisionId());
        assertEquals(delegationId, resultEvidence.delegationId());
        assertEquals(waiting.decisionId(), resultEvidence.policyDecisionId());
        assertEquals(waiting.decisionId(), resultEvidence.approvalId());
        assertEquals(action.actionId(), resultEvidence.actionId());
        assertEquals(completed.resultId(), resultEvidence.resultId());
        assertEquals(EvidenceStatus.VERIFIED, resultEvidence.status());
        var facts = new ArtifactEvidenceApplicationService(fixture.database)
                .executionEvidenceRepository();
        assertTrue(facts.routeExists(ORG, run.runId(), route.decision().decisionId()));
        assertTrue(facts.delegationExists(ORG, run.runId(), delegationId));
        assertTrue(facts.actionExists(ORG, run.runId(), action.actionId()));
        assertTrue(facts.resultExists(ORG, run.runId(), completed.resultId()));
        var persistedRoute = facts.findRoute(ORG, run.runId(), route.decision().decisionId()).orElseThrow();
        assertEquals(route.decision().instance().agentProfileId(), persistedRoute.agentProfileId());
        assertEquals(route.decision().instance().agentInstanceId(), persistedRoute.agentInstanceId());
        assertEquals(EXECUTOR_HTTP, persistedRoute.executorId());
        var persistedResult = facts.findResult(ORG, run.runId(), completed.resultId()).orElseThrow();
        assertEquals(route.decision().instance().agentInstanceId(), persistedResult.agentInstanceId());
        assertEquals(EXECUTOR_HTTP, persistedResult.executorId());
        assertEquals(route.decision().decisionId(), persistedResult.routeDecisionId());
        assertEquals(delegationId, persistedResult.delegationId());
        assertEquals(waiting.decisionId(), persistedResult.policyDecisionId());
        assertEquals(waiting.decisionId(), persistedResult.approvalId());
        assertEquals(action.actionId(), persistedResult.actionId());

        ActionLedgerRepository actionLedger = new ActionLedgerRepository(fixture.database, false);
        ActionRecord actionRecord = actionLedger.findByActionId(ORG, run.runId(),
                action.actionId().value()).orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, actionRecord.state());
        assertEquals(action.actionDigest(), actionRecord.actionDigest());
        assertEquals(delegationId, actionRecord.delegationId());
        assertEquals(waiting.decisionId(), actionRecord.policyDecisionId());
        assertEquals(waiting.decisionId(), actionRecord.approvalId());

        AdapterOperationLedgerRepository operationLedger =
                new AdapterOperationLedgerRepository(fixture.database);
        assertCanonicalOperationReference(operationLedger.findOperationsByAction(
                ORG, run.runId(), action.actionId()), action, delegationId, waiting.decisionId());
        assertCanonicalOperationReference(operationLedger.findOperationsByDelegation(
                ORG, run.runId(), delegationId), action, delegationId, waiting.decisionId());
        assertCanonicalOperationReference(operationLedger.findOperationsByPolicyDecision(
                ORG, run.runId(), waiting.decisionId()), action, delegationId, waiting.decisionId());
        assertCanonicalOperationReference(operationLedger.findOperationsByApproval(
                ORG, run.runId(), waiting.decisionId()), action, delegationId, waiting.decisionId());
        AdapterOperationLedgerRepository.OperationReference verified = operationLedger
                .findOperationsByAction(ORG, run.runId(), action.actionId()).stream()
                .filter(reference -> "VERIFIED".equals(reference.governanceContextStatus()))
                .findFirst().orElseThrow();
        assertNotNull(verified.evidenceId());
        assertFalse(operationLedger.findOperationsByEvidence(ORG, run.runId(),
                verified.evidenceId()).isEmpty());
    }

    private static void assertCanonicalOperationReference(
            List<AdapterOperationLedgerRepository.OperationReference> references,
            AgentAdapter.ActionRequest action, StableId delegationId, StableId approvalId) {
        AdapterOperationLedgerRepository.OperationReference reference = references.stream()
                .filter(candidate -> "VERIFIED".equals(candidate.governanceContextStatus()))
                .findFirst().orElseThrow();
        assertEquals(action.actionId(), reference.actionId());
        assertEquals(action.actionDigest(), reference.actionDigest());
        assertEquals(delegationId, reference.delegationId());
        assertEquals(approvalId, reference.policyDecisionId());
        assertEquals(approvalId, reference.approvalId());
    }

    @Test
    void independentPythonExecutorProcessCompletesTheHeterogeneousActionPath() throws Exception {
        Fixture fixture = fixture();
        // The Java HttpServer fixture remains covered by the deterministic
        // protocol tests, but this proof uses only the separate Python process.
        fixture.stub.close();
        // Keep the independent process inside the persisted ResourceSpace so
        // the production composition-owned verifier can prove the result.
        Path pythonRoot = fixture.resourceRoot.resolve("python-executor-root");
        PythonExecutorProcess process = startPythonExecutor(pythonRoot);
        resources.add(process);
        HttpAgentAdapter python = new HttpAgentAdapter(EXECUTOR_HTTP,
                new StableId("node-http-adapter-p1-13"), process.endpoint(),
                new HttpAgentAdapter.SecretRef("process-secret"), ignored -> "process-secret",
                List.of(capability(CAP_WRITE, "write", Set.of("write"), GovernanceLevel.MANAGED)),
                GovernanceLevel.MANAGED, new AgentAdapter.AdapterLimits(2, 32, 60_000),
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(10), 0);
        resources.add(python);
        assertEquals(AgentAdapter.HealthState.AVAILABLE, python.health(fixture.now).state());

        RunRecord run = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-python-process")).value();
        ExecutorRouter router = new ExecutorRouter(fixture.registry, fixture.organizations,
                fixture.missions, fixture.resources, fixture.publisher, fixture.clock);
        RunApplicationService controls = new RunApplicationService(router,
                id -> id.equals(EXECUTOR_HTTP) ? java.util.Optional.of(python)
                        : java.util.Optional.empty(), new SqliteRunControlJournal(fixture.database),
                fixture.publisher, fixture.clock);
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.registerRun(new RunApplicationService.RunRegistration(
                        ORG, MISSION, run.runId(), SPACE, POLICY_DEFAULT,
                        "trace-python-process", fixture.now)).outcome());
        assertEquals(RunApplicationService.Outcome.ACCEPTED,
                controls.route(routeRequest(fixture, "route-python-delegator", run.runId(),
                        NODE_REASSIGN, PROFILE_READER, BINDING_READER, CAP_READ, "read")).outcome());
        RunApplicationService.RouteControlResult route = controls.route(routeRequest(fixture,
                "route-python-execution", run.runId(), NODE_HTTP, PROFILE_WRITER,
                BINDING_WRITER, CAP_WRITE, "read", "write"));
        assertEquals(RunApplicationService.Outcome.ACCEPTED, route.outcome());

        StableId delegationId = new StableId("delegation-python-process");
        DelegationLeaseService delegations = new DelegationLeaseService(fixture.database, fixture.clock);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        delegationId, ORG, run.runId(), null,
                        new StableId("instance-route-python-delegator"),
                        route.decision().instance().agentInstanceId(),
                        Set.of(CAP_WRITE.value()), new DelegationResourceScope(new ResourceSpaceRef(SPACE),
                                Set.of("write")), DelegationBudget.of(2), fixture.now.minusSeconds(1),
                        fixture.now.plusSeconds(300), "independent python executor")).outcome());

        AdapterExecutionService execution = new AdapterExecutionService(controls,
                id -> id.equals(EXECUTOR_HTTP) ? java.util.Optional.of(python)
                        : java.util.Optional.empty(),
                new ApprovalService(fixture.database, fixture.clock, Duration.ofMinutes(5)),
                new ArtifactEvidenceApplicationService(fixture.database,
                        new LocalArtifactContentVerifier(fixture.resources, fixture.clock), fixture.clock), delegations,
                new UsageFactRepository(fixture.database),
                new ActionLedgerRepository(fixture.database, false),
                new AdapterOperationLedgerRepository(fixture.database), fixture.clock);
        AdapterExecutionService.ExecuteCommand command = new AdapterExecutionService.ExecuteCommand(
                ORG, run.runId(), NODE_HTTP, new StableId("execute-python-process"),
                Map.of("fixedPlan", "true"), new AgentAdapter.Budget(60_000, 2, 10_000),
                Set.of("write"), Duration.ofMinutes(5), fixture.now,
                route.decision().instance().agentInstanceId(), delegationId, "local-owner");
        AdapterExecutionService.ExecutionResult waiting = execution.execute(command);
        assertEquals("WAITING_APPROVAL", waiting.status(),
                waiting.code() + ":" + waiting.message());
        AgentAdapter.ActionRequest action = new AgentAdapter.ActionRequest(
                new StableId("python-action-" + run.runId().value()),
                new StableId("python-action-key-" + run.runId().value()), CAP_WRITE, "write",
                sha256(("python-action:" + run.runId().value()).getBytes(StandardCharsets.UTF_8)),
                Map.of("path", "approved-by-python-" + run.runId().value() + ".txt",
                        "readOnly", "false"));
        assertEquals(ApprovalService.Outcome.ALLOWED_ONCE,
                new ApprovalService(fixture.database, fixture.clock, Duration.ofMinutes(5)).decide(
                        new ApprovalService.DecisionCommand(waiting.decisionId(), ORG, run.runId(),
                                route.decision().instance().agentInstanceId(), action.actionDigest(),
                                "ALLOW_ONCE", "python process approval", true,
                                "human:python-e2e", "local-owner")).outcome());
        AdapterExecutionService.ExecutionResult completed = execution.continueAfterApproval(
                new AdapterExecutionService.ApprovalCommand(waiting.decisionId(), ORG,
                        run.runId(), route.decision().instance().agentInstanceId(),
                        action.actionDigest()));
        assertEquals("COMPLETED", completed.status(), completed.code() + ":" + completed.message());
        assertTrue(Files.exists(pythonRoot.resolve("approved-by-python-" + run.runId().value() + ".txt")));
        assertEquals(1, process.resultCalls(run.runId().value()),
                "the independent Executor must receive one terminal result request");

        ActionRecord actionRecord = new ActionLedgerRepository(fixture.database, false)
                .findByActionId(ORG, run.runId(), action.actionId().value()).orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, actionRecord.state());
        assertEquals(action.actionDigest(), actionRecord.actionDigest());
        assertCanonicalOperationReference(new AdapterOperationLedgerRepository(fixture.database)
                        .findOperationsByAction(ORG, run.runId(), action.actionId()),
                action, delegationId, waiting.decisionId());

        EvidenceRecord resultEvidence = new ArtifactEvidenceApplicationService(fixture.database)
                .findEvidenceForRun(ORG, run.runId()).stream()
                .filter(value -> completed.resultId().equals(value.resultId())
                        && value.artifactId() != null)
                .findFirst().orElseThrow();
        assertEquals(delegationId, resultEvidence.delegationId());
        assertEquals(waiting.decisionId(), resultEvidence.policyDecisionId());
        assertEquals(waiting.decisionId(), resultEvidence.approvalId());
        assertEquals(action.actionId(), resultEvidence.actionId());
        assertEquals(EvidenceStatus.VERIFIED, resultEvidence.status(),
                "the composition-owned verifier must prove the independent process artifact");
        UsageFactRepository usage = new UsageFactRepository(fixture.database);
        assertEquals(11, usage.findUsage(ORG, run.runId(), completed.resultId()).orElseThrow()
                .inputTokens());
        assertEquals(3, usage.findBudget(ORG, run.runId()).orElseThrow().actionLimit());
    }

    private Fixture fixture() throws Exception {
        Instant now = Instant.now().minusMillis(50);
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path databasePath = tempDir.resolve("local-alpha.sqlite3");
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(databasePath));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        CapabilityDescriptor write = capability(CAP_WRITE, "write", Set.of("write"),
                GovernanceLevel.MANAGED);
        register(registry, EXECUTOR_BUILTIN, "builtin-query", GovernanceLevel.GOVERNED,
                List.of(capability(CAP_READ, "read-tool", Set.of("read"), GovernanceLevel.GOVERNED)),
                "register-builtin");
        register(registry, EXECUTOR_HTTP, "http-agent", GovernanceLevel.MANAGED,
                List.of(capability(CAP_READ, "inspect", Set.of("read"), GovernanceLevel.MANAGED),
                        write), "register-http");

        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        organizations.createOrganization(new Organization(ORG, "Local Alpha Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE_READER, ORG, "Reader", "read-only role",
                List.of(requirement(CAP_READ, "read", GovernanceLevel.MANAGED))));
        organizations.createRole(new RoleDefinition(ROLE_WRITER, ORG, "Reference Writer",
                "external reference role", List.of(requirement(CAP_WRITE, "write", GovernanceLevel.MANAGED))));
        organizations.createProfile(new AgentProfile(PROFILE_READER, ORG, ROLE_READER,
                "Reader profile", "read fixed plan", "memory:run", true));
        organizations.createProfile(new AgentProfile(PROFILE_WRITER, ORG, ROLE_WRITER,
                "Reference profile", "request gateway action", "memory:run", true));
        Instant validUntil = now.plus(Duration.ofHours(1));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-reader-builtin-p1-13"), ORG, PROFILE_READER,
                EXECUTOR_BUILTIN, 0, now.minusSeconds(1), validUntil));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-reader-http-p1-13"), ORG, PROFILE_READER,
                EXECUTOR_HTTP, 1, now.minusSeconds(1), validUntil));
        organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-writer-http-p1-13"), ORG, PROFILE_WRITER,
                EXECUTOR_HTTP, 0, now.minusSeconds(1), validUntil));

        Path resourceRoot = tempDir.resolve("resource-space");
        Files.createDirectories(resourceRoot);
        ResourceSpace resourceSpace = new ResourceSpace(SPACE, ORG, "file",
                resourceRoot.toString(), false, true, List.of(), null, "retain-test-only");
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        resources.createResourceSpace(resourceSpace);
        // The mission's default policy allows only low-risk reads.  Every other
        // operation is denied until a separately recorded human decision exists.
        PolicySetRef policyRef = new PolicySetRef(POLICY_DEFAULT, 1);
        resources.createPolicySet(new PolicySet(policyRef, ORG, Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING_READER, ORG, policyRef,
                PROFILE_READER, null));
        resources.bindPolicy(new PolicyBinding(BINDING_WRITER, ORG, policyRef,
                PROFILE_WRITER, null));

        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, clock);
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, policyRef,
                "classify a local alpha result", List.of("application/json"),
                List.of("read complete", "approved write result")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE, List.of(
                new PlanNode(NODE_READ, "read", "read local fixture", List.of()),
                new PlanNode(NODE_HTTP, "reference", "request external reference", List.of(NODE_READ)),
                new PlanNode(NODE_REASSIGN, "read", "safe backup rehearsal", List.of(NODE_READ)))));
        missions.confirmPlan(MISSION, 1);

        ExecutorService workers = Executors.newSingleThreadExecutor();
        BuiltinQueryAgentAdapter builtin = new BuiltinQueryAgentAdapter(
                EXECUTOR_BUILTIN, (request, tools, governed, listener, directory) ->
                        new FakeQueryEngine(request.runId(), listener),
                List.of(readTool()), List.of(capability(CAP_READ, "read-tool", Set.of("read"),
                        GovernanceLevel.GOVERNED)), new GovernedToolExecutor(ActionGate.instance()),
                GovernanceLevel.GOVERNED, true, scope -> resourceRoot.toString(),
                2, 64, 60_000, workers, true);
        ReferenceStub stub = new ReferenceStub();
        stub.start();
        HttpAgentAdapter http = new HttpAgentAdapter(EXECUTOR_HTTP,
                new StableId("node-http-adapter-p1-13"), stub.endpoint(),
                new HttpAgentAdapter.SecretRef("env:local-alpha-reference"), ignored -> "alpha-secret",
                List.of(capability(CAP_READ, "inspect", Set.of("read"), GovernanceLevel.MANAGED),
                        capability(CAP_WRITE, "write", Set.of("write"), GovernanceLevel.MANAGED)),
                GovernanceLevel.MANAGED, new AgentAdapter.AdapterLimits(2, 32, 60_000),
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(10), 0);
        LocalAlphaHeterogeneousE2ETest.this.resources.add(builtin);
        LocalAlphaHeterogeneousE2ETest.this.resources.add(http);
        LocalAlphaHeterogeneousE2ETest.this.resources.add(stub);
        return new Fixture(database, databasePath, clock, now, resourceRoot, resourceSpace,
                publisher, registry, organizations, resources, missions, builtin, http, stub);
    }

    private RunApplicationService controls(Fixture fixture, RunRecord run) {
        RunApplicationService controls = new RunApplicationService(fixture.router(),
                id -> id.equals(EXECUTOR_BUILTIN) ? java.util.Optional.of(fixture.builtin)
                        : id.equals(EXECUTOR_HTTP) ? java.util.Optional.of(fixture.http)
                        : java.util.Optional.empty(), new SqliteRunControlJournal(fixture.database),
                fixture.publisher, fixture.clock);
        return controls;
    }

    private static void register(ExecutorRegistry registry, StableId id, String adapterType,
                                 GovernanceLevel governance, List<CapabilityDescriptor> capabilities,
                                 String key) {
        assertTrue(registry.register(new ExecutorRegistry.RegistrationRequest(id, adapterType,
                SchemaVersion.V1_0, governance, capabilities, key)).accepted());
        assertEquals(ExecutorRegistry.Outcome.UPDATED,
                registry.heartbeat(new ExecutorRegistry.HealthUpdate(id, 1_000,
                        ExecutorStatus.AVAILABLE, "local_alpha_ready")).outcome());
    }

    private static CapabilityDescriptor capability(StableId id, String name, Set<String> operations,
                                                   GovernanceLevel governance) {
        return new CapabilityDescriptor(id, name, SchemaVersion.V1_0, operations, governance);
    }

    private static CapabilityRequirement requirement(StableId id, String operation,
                                                     GovernanceLevel governance) {
        return new CapabilityRequirement(id, SchemaVersion.V1_0, Set.of(operation), governance);
    }

    private ExecutorRouter.RouteRequest routeRequest(Fixture fixture, String key, StableId runId,
                                                      StableId nodeId, StableId profile,
                                                      StableId binding, StableId capability,
                                                      String operation) {
        return routeRequest(fixture, key, runId, nodeId, profile, binding, capability,
                operation, operation);
    }

    private ExecutorRouter.RouteRequest routeRequest(Fixture fixture, String key, StableId runId,
                                                      StableId nodeId, StableId profile,
                                                      StableId binding, StableId capability,
                                                      String resourceOperation,
                                                      String capabilityOperation) {
        return new ExecutorRouter.RouteRequest(new StableId(key), ORG, MISSION, runId, nodeId,
                profile, new StableId("instance-" + key), new StableId("assignment-lease-" + key),
                new StableId("policy-lease-" + key), binding, SPACE,
                new PolicySetRef(POLICY_DEFAULT, 1), resourceOperation, SchemaVersion.V1_0,
                List.of(requirement(capability, capabilityOperation, GovernanceLevel.MANAGED)),
                Duration.ofMinutes(5), "trace-p1-13-" + key, fixture.now);
    }

    private AgentAdapter.StartRequest startRequest(ExecutorRouter.RouteDecision decision,
                                                   String startKey) {
        return new AgentAdapter.StartRequest(new StableId(startKey), decision.request().runId(),
                decision.assignment(), decision.assignmentLease(), decision.instance(),
                new AgentAdapter.Budget(60_000, 10, 1_000_000),
                new AgentAdapter.ResourceScope(new ResourceSpaceRef(SPACE),
                        new PolicySetRef(POLICY_DEFAULT, 1), Set.of("read")),
                Map.of("prompt", "fixed local alpha plan"), decision.request().requestedAt());
    }

    private RunApplicationService.NodeIdentity identity(ExecutorRouter.RouteDecision decision) {
        return new RunApplicationService.NodeIdentity(ORG, decision.request().runId(),
                decision.request().nodeId(), decision.instance().agentInstanceId(),
                decision.assignmentLease().leaseId(), decision.policyLease().leaseId());
    }

    private RunApplicationService.NodeOutcomeCommand outcome(ExecutorRouter.RouteDecision decision,
                                                              RunApplicationService.NodeOutcome outcome,
                                                              String reason) {
        return new RunApplicationService.NodeOutcomeCommand(ORG, decision.request().runId(),
                decision.request().nodeId(), identity(decision), outcome, reason, null,
                decision.request().requestedAt());
    }

    private ApprovalService.RequestCommand approvalRequest(StableId decisionId, StableId runId,
                                                            AgentInstanceRef instance,
                                                            AgentAdapter.ActionRequest action,
                                                            String digest) {
        return new ApprovalService.RequestCommand(decisionId, ORG, runId,
                instance.agentInstanceId(), action.actionId(), digest,
                "write request for local alpha result", RiskLevel.HIGH,
                new StableId("delegation-alpha"), new PolicySetRef(POLICY_DEFAULT, 1),
                "default-deny-write", "write", new ResourceSpaceRef(SPACE),
                Duration.ofMinutes(5));
    }

    private ApprovalService.ConsumeCommand consumeCommand(StableId decisionId, StableId runId,
                                                           AgentInstanceRef instance,
                                                           AgentAdapter.ActionRequest action,
                                                           String digest) {
        return new ApprovalService.ConsumeCommand(decisionId, ORG, runId,
                instance.agentInstanceId(), action.actionId(), digest,
                new StableId("delegation-alpha"), new PolicySetRef(POLICY_DEFAULT, 1),
                "write", new ResourceSpaceRef(SPACE), true);
    }

    private ActionEnvelope allowedEnvelope(StableId runId, AgentInstanceRef instance) {
        return ActionEnvelope.forTool(ORG.value(), "workflow-p1-13", runId.value(),
                "trace-p1-13", instance.agentInstanceId().value(), null, null,
                NODE_HTTP.value(), 1, "alpha_write", "write", "alpha-resource",
                "{\"path\":\"approved.txt\",\"content\":\"allowed\"}");
    }

    private static Tool<ToolInput> readTool() {
        return new Tool<>() {
            @Override public String name() { return "read-tool"; }
            @Override public String description() { return "offline local read"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input,
                                             com.ouisani.aios.core.tool.ToolContext context) {
                return ToolOutput.ok("read-complete");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    private static Tool<ToolInput> writeTool(AtomicInteger sideEffects) {
        return new Tool<>() {
            @Override public String name() { return "alpha_write"; }
            @Override public String description() { return "test-only governed write"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input,
                                             com.ouisani.aios.core.tool.ToolContext context) {
                sideEffects.incrementAndGet();
                return ToolOutput.ok("write-complete");
            }
            @Override public SafetyCheckResult checkPermissionDetailed(ToolInput input,
                                                                         com.ouisani.aios.core.tool.ToolContext context) {
                return SafetyCheckResult.safetyAsk("human approval required");
            }
        };
    }

    private static AgentAdapter.AdapterResult await(BuiltinQueryAgentAdapter adapter,
                                                     StableId runId) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            AgentAdapter.AdapterResult result = adapter.result(runId);
            if (result.status() != AgentAdapter.ResultStatus.RUNNING) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("builtin adapter did not finish in time");
    }

    private static String sha256(byte[] bytes) throws Exception {
        return "sha256:" + java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private PythonExecutorProcess startPythonExecutor(Path root) throws Exception {
        Path script = Path.of(System.getProperty("user.dir"), "scripts",
                "python-http-executor.py");
        List<String> commands = System.getProperty("os.name", "").toLowerCase()
                .contains("win") ? List.of("python", "python3") : List.of("python3", "python");
        Exception last = null;
        for (String command : commands) {
            Process process = null;
            try {
                process = new ProcessBuilder(command, script.toString(), "--port", "0",
                        "--root", root.toString(), "--secret", "process-secret",
                        "--executor-id", EXECUTOR_HTTP.value(), "--capability-id", CAP_WRITE.value(),
                        "--operation", "write")
                        .redirectErrorStream(true)
                        .start();
                BufferedReader output = new BufferedReader(new InputStreamReader(
                        process.getInputStream(), StandardCharsets.UTF_8));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                String line;
                while (System.nanoTime() < deadline && (line = output.readLine()) != null) {
                    JsonObject ready = JsonParser.parseString(line).isJsonObject()
                            ? JsonParser.parseString(line).getAsJsonObject() : null;
                    if (ready != null && "READY".equals(ready.get("status").getAsString())) {
                        return new PythonExecutorProcess(process,
                                Integer.parseInt(ready.get("port").getAsString()), root);
                    }
                    if (!process.isAlive()) break;
                }
                if (process.isAlive()) process.destroyForcibly();
            } catch (Exception failure) {
                last = failure;
                if (process != null && process.isAlive()) process.destroyForcibly();
            }
        }
        throw new IllegalStateException("independent Python Executor did not start", last);
    }

    private static final class PythonExecutorProcess implements AutoCloseable {
        private final Process process;
        private final int port;
        private final Path root;

        private PythonExecutorProcess(Process process, int port, Path root) {
            this.process = process;
            this.port = port;
            this.root = root;
        }

        private URI endpoint() {
            return URI.create("http://127.0.0.1:" + port + "/");
        }

        private int resultCalls(String runId) throws Exception {
            Path counter = root.resolve("result-calls-" + runId + ".txt");
            return Files.exists(counter) ? Integer.parseInt(Files.readString(counter)) : 0;
        }

        @Override
        public void close() throws Exception {
            if (!process.isAlive()) return;
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
        }
    }

    private record Fixture(SqliteConnectionFactory database, Path databasePath, Clock clock,
                           Instant now, Path resourceRoot, ResourceSpace resourceSpace,
                           RecordingPublisher publisher, ExecutorRegistry registry,
                           OrganizationApplicationService organizations,
                           ResourceSpaceApplicationService resources,
                           MissionApplicationService missions,
                           BuiltinQueryAgentAdapter builtin, HttpAgentAdapter http,
                           ReferenceStub stub) {
        private ExecutorRouter router() {
            return new ExecutorRouter(registry, organizations, missions, resources,
                    publisher, clock);
        }
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<ControlPlaneEvent> events = new CopyOnWriteArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event);
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "local-alpha");
        }
    }

    private static final class FakeQueryEngine extends QueryEngine {
        private final StableId runId;
        private final QueryEngineEventListener listener;

        private FakeQueryEngine(StableId runId, QueryEngineEventListener listener) {
            super(null, "fake-llm-local-alpha", "C:\\local-alpha", List.of(),
                    new GovernedToolExecutor(ActionGate.instance()), listener, () -> runId.value());
            this.runId = runId;
            this.listener = listener;
        }

        @Override
        public String query(String prompt) {
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.started(
                    runId.value(), prompt.length()));
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.actionRequested(
                    runId.value(), "read-tool", "sha256:fake-read", true));
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.result(
                    runId.value(), "read-tool", "sha256:fake-read", true));
            return "fixed fake llm result";
        }
    }

    private static final class ReferenceStub implements AutoCloseable {
        private static final String SECRET = "alpha-secret";
        private final AtomicInteger startCalls = new AtomicInteger();
        private HttpServer server;
        private volatile String actionDigest = "sha256:unset";
        private volatile String leaseId = "lease-unset";
        private volatile String agentInstanceId = "instance-unset";
        private volatile String agentProfileId = "profile-writer-p1-13";

        private void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        private URI endpoint() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        }

        @Override
        public void close() {
            if (server != null) server.stop(0);
        }

        private void handle(HttpExchange exchange) throws IOException {
            try {
                if (!("Bearer " + SECRET).equals(exchange.getRequestHeaders()
                        .getFirst("Authorization"))) {
                    write(exchange, 401, "{\"error\":{\"code\":\"unauthorized\",\"message\":\"denied\"}}");
                    return;
                }
                String path = exchange.getRequestURI().getPath();
                if ("GET".equals(exchange.getRequestMethod()) && "/health".equals(path)) {
                    write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-http-p1-13\","
                            + "\"state\":\"AVAILABLE\",\"load\":0.1}");
                    return;
                }
                if ("POST".equals(exchange.getRequestMethod()) && "/runs".equals(path)) {
                    JsonObject body = JsonParser.parseString(new String(
                            exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    startCalls.incrementAndGet();
                    leaseId = body.get("leaseId").getAsString();
                    agentInstanceId = body.get("agentInstanceId").getAsString();
                    agentProfileId = body.get("agentProfileId").getAsString();
                    write(exchange, 202, "{\"schemaVersion\":\"1.0\",\"status\":\"ACCEPTED\","
                            + "\"executorId\":\"" + body.get("executorId").getAsString() + "\","
                            + "\"nodeId\":\"node-http-adapter-p1-13\",\"leaseId\":\""
                            + body.get("leaseId").getAsString() + "\",\"runId\":\""
                            + body.get("runId").getAsString() + "\",\"state\":\"STARTING\"}");
                    return;
                }
                String runId = path.split("/").length > 2 ? path.split("/")[2] : "";
                if ("GET".equals(exchange.getRequestMethod()) && path.endsWith("/events")) {
                    write(exchange, 200, events(runId));
                    return;
                }
                if ("GET".equals(exchange.getRequestMethod()) && path.endsWith("/result")) {
                    write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-http-p1-13\","
                            + "\"nodeId\":\"node-http-adapter-p1-13\",\"runId\":\"" + runId
                            + "\",\"leaseId\":\"" + leaseId
                            + "\",\"status\":\"SUCCEEDED\",\"summary\":\"reference complete\","
                            + "\"artifacts\":[],\"evidence\":[]}");
                    return;
                }
                write(exchange, 404, "{\"error\":{\"code\":\"not_found\",\"message\":\"not found\"}}");
            } finally {
                exchange.close();
            }
        }

        private String events(String runId) {
            return "[{\"schemaVersion\":\"1.0\",\"eventId\":\"event-http-progress-p1-13\","
                    + "\"type\":\"AGENT_INSTANCE_PROGRESS\",\"sequence\":1,"
                    + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"traceId\":\"trace-p1-13\","
                    + "\"executorId\":\"executor-http-p1-13\",\"runId\":\"" + runId
                    + "\",\"nodeId\":\"node-http-adapter-p1-13\",\"leaseId\":\""
                    + leaseId + "\",\"state\":\"RUNNING\",\"message\":\"action pending\","
                    + "\"actionRequest\":{\"actionId\":\"action-http-p1-13\","
                    + "\"idempotencyKey\":\"action-key-http-p1-13\",\"capabilityId\":\"cap-write-p1-13\","
                    + "\"operation\":\"write\",\"actionDigest\":\"" + actionDigest
                    + "\",\"inputSummary\":{\"path\":\"approved.txt\"}},"
                    + "\"organizationId\":\"org-p1-13\",\"agentProfileId\":\""
                    + agentProfileId + "\",\"agentInstanceId\":\"" + agentInstanceId
                    + "\",\"resourceSpaceId\":\"space-p1-13\","
                    + "\"payload\":{\"kind\":\"agent.action_requested\",\"fields\":{}}}]";
        }

        private static void write(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }
}
