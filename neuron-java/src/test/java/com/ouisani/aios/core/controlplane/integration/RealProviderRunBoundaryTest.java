package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionService;
import com.ouisani.aios.core.controlplane.application.AdapterOperationLedgerRepository;
import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.application.SqliteRunControlJournal;
import com.ouisani.aios.core.controlplane.application.UsageFactRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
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
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.llm.LlmProvider;
import com.ouisani.aios.core.llm.ComputeCore;
import com.ouisani.aios.core.llm.LlmUsage;
import com.ouisani.aios.core.llm.LlmCallContext;
import com.ouisani.aios.core.llm.ProviderCallContext;
import com.ouisani.aios.core.config.ProviderCredentialResolver;
import com.ouisani.aios.core.config.ProviderRuntimeConfig;
import com.ouisani.aios.core.config.RuntimeProfile;
import com.ouisani.aios.drivers.llm.OpenAiAdapter;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in external-boundary proof.  The default Maven test suite never reaches
 * the network.  Run explicitly with {@code -Daios.real.provider.run=true}
 * after supplying the provider through the repository-local .env or process
 * environment.  The key is consumed in memory and is never printed.
 */
class RealProviderRunBoundaryTest {

    private static final StableId ORG = new StableId("org-real-provider-boundary");
    private static final StableId ROLE = new StableId("role-real-provider-boundary");
    private static final StableId PROFILE = new StableId("profile-real-provider-boundary");
    private static final StableId EXECUTOR = new StableId("executor-real-provider-boundary");
    private static final StableId CAPABILITY = new StableId("cap-real-provider-infer");
    private static final StableId SPACE = new StableId("space-real-provider-boundary");
    private static final StableId POLICY = new StableId("policy-real-provider-boundary");
    private static final StableId BINDING = new StableId("binding-real-provider-boundary");
    private static final StableId MISSION = new StableId("mission-real-provider-boundary");
    private static final StableId DELEGATOR_NODE = new StableId("node-real-provider-delegator");
    private static final StableId NODE = new StableId("node-real-provider-boundary");

    @TempDir
    Path tempDir;

    @Test
    void realProviderCrossesRunBoundaryAndWritesCanonicalEvidence() throws Exception {
        Assumptions.assumeTrue(realProviderEnabled(),
                "opt-in only: set -Daios.real.provider.run=true to use a real Provider");

        Map<String, String> providerEnvironment = dotenvOrEnvironment();
        ProviderRuntimeConfig providerConfig = ProviderRuntimeConfig.resolve(
                Map.of(), providerEnvironment, Map.of(), RuntimeProfile.EXPERIMENTAL);
        String apiKey = ProviderCredentialResolver.resolve(providerConfig, providerEnvironment)
                .orElseThrow(() -> new IllegalStateException(
                        "real provider SecretRef is not resolvable"));
        Assumptions.assumeTrue(providerConfig.configured(),
                "provider endpoint/model/SecretRef are not configured");

        Instant now = Instant.now().minusSeconds(2);
        Clock clock = Clock.systemUTC();
        Path databasePath = tempDir.resolve("real-provider-boundary.sqlite3");
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(databasePath));
        RecordingPublisher publisher = new RecordingPublisher();

        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        CapabilityDescriptor capability = new CapabilityDescriptor(CAPABILITY,
                "provider-inference", SchemaVersion.V1_0,
                Set.of(ProviderAgentAdapter.INFER_OPERATION), GovernanceLevel.MANAGED);
        assertTrue(registry.register(new ExecutorRegistry.RegistrationRequest(
                EXECUTOR, ProviderAgentAdapter.ADAPTER_TYPE, SchemaVersion.V1_0,
                GovernanceLevel.MANAGED, List.of(capability), "real-provider-registration"))
                .accepted());
        assertTrue(registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR,
                System.currentTimeMillis(), ExecutorStatus.AVAILABLE,
                "REAL_PROVIDER_BOUNDARY_READY")).accepted());

        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        assertTrue(organizations.createOrganization(new Organization(
                ORG, "Real Provider Boundary", OrganizationStatus.ACTIVE)).accepted());
        CapabilityRequirement requirement = new CapabilityRequirement(CAPABILITY,
                SchemaVersion.V1_0, Set.of(ProviderAgentAdapter.INFER_OPERATION),
                GovernanceLevel.MANAGED);
        assertTrue(organizations.createRole(new RoleDefinition(ROLE, ORG,
                "Provider operator", "bounded provider inference", List.of(requirement))).accepted());
        assertTrue(organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE,
                "Real provider profile", "bounded answer", "memory:run", true)).accepted());
        Instant validUntil = now.plus(Duration.ofMinutes(20));
        assertTrue(organizations.createAssignment(new ExecutorAssignment(
                new StableId("assignment-real-provider-boundary"), ORG, PROFILE, EXECUTOR,
                0, now.minusSeconds(1), validUntil)).accepted());

        Path resourceRoot = tempDir.resolve("resource-space");
        Files.createDirectories(resourceRoot);
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        assertTrue(resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                resourceRoot.toString(), false, true, List.of(), null,
                "retain-test-only")).accepted());
        PolicySetRef policyRef = new PolicySetRef(POLICY, 1);
        assertTrue(resources.createPolicySet(new PolicySet(policyRef, ORG,
                Set.of(ProviderAgentAdapter.INFER_OPERATION), Set.of(SPACE))).accepted());
        assertTrue(resources.bindPolicy(new PolicyBinding(BINDING, ORG, policyRef,
                PROFILE, null)).accepted());

        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, clock);
        assertTrue(missions.createMission(new MissionSpec(MISSION, ORG, SPACE, policyRef,
                "answer one bounded question with the configured Provider",
                List.of("text/plain"), List.of("provider result written"))).accepted());
        assertTrue(missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(DELEGATOR_NODE, "provider", "authorize provider answer", List.of()),
                        new PlanNode(NODE, "provider", "bounded provider answer",
                                List.of(DELEGATOR_NODE)))))
                .accepted());
        assertTrue(missions.confirmPlan(MISSION, 1).accepted());
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "real-provider-run-boundary")).value();
        assertNotNull(run);

        CountingProvider provider = new CountingProvider(new OpenAiAdapter(apiKey,
                providerConfig.endpoint(), providerConfig.model(), 90));
        ProviderAgentAdapter adapter = new ProviderAgentAdapter(EXECUTOR,
                provider,
                capability, GovernanceLevel.MANAGED,
                new AgentAdapter.AdapterLimits(1, 32, 120_000), clock);
        try {
            ExecutorRouter router = new ExecutorRouter(registry, organizations, missions,
                    resources, publisher, clock);
            RunApplicationService controls = new RunApplicationService(router,
                    id -> id.equals(EXECUTOR) ? java.util.Optional.of(adapter)
                            : java.util.Optional.empty(), new SqliteRunControlJournal(database),
                    publisher, clock);
                    assertEquals(RunApplicationService.Outcome.ACCEPTED,
                    controls.registerRun(new RunApplicationService.RunRegistration(
                            ORG, MISSION, run.runId(), SPACE, POLICY,
                            "trace-real-provider-boundary", now,
                            List.of(DELEGATOR_NODE, NODE))).outcome());
            ExecutorRouter.RouteRequest delegatorRequest = routeRequest(
                    "route-real-provider-delegator", run.runId(), DELEGATOR_NODE,
                    "instance-real-provider-delegator", "assignment-lease-real-provider-delegator",
                    "policy-lease-real-provider-delegator");
            RunApplicationService.RouteControlResult delegatorRoute = controls.route(delegatorRequest);
            assertEquals(RunApplicationService.Outcome.ACCEPTED, delegatorRoute.outcome(),
                    delegatorRoute.reasonCode() + ":" + delegatorRoute.message());
            ExecutorRouter.RouteRequest routeRequest = new ExecutorRouter.RouteRequest(
                    new StableId("route-real-provider-boundary"), ORG, MISSION, run.runId(), NODE,
                    PROFILE, new StableId("instance-real-provider-boundary"),
                    new StableId("assignment-lease-real-provider-boundary"),
                    new StableId("policy-lease-real-provider-boundary"), BINDING, SPACE,
                    policyRef, ProviderAgentAdapter.INFER_OPERATION, SchemaVersion.V1_0,
                    List.of(requirement), Duration.ofMinutes(5),
                    "trace-real-provider-boundary", now);
            RunApplicationService.RouteControlResult route = controls.route(routeRequest);
            assertEquals(RunApplicationService.Outcome.ACCEPTED, route.outcome(),
                    route.reasonCode() + ":" + route.message());

            StableId delegationId = new StableId("delegation-real-provider-boundary");
            DelegationLeaseService delegations = new DelegationLeaseService(database, clock);
            DelegationLeaseService.ServiceResult<?> rootDelegation = delegations.issueRoot(
                    new DelegationLeaseService.RootRequest(
                            delegationId, ORG, run.runId(), null,
                            delegatorRoute.decision().instance().agentInstanceId(),
                            route.decision().instance().agentInstanceId(),
                            Set.of(CAPABILITY.value()),
                            new DelegationResourceScope(new ResourceSpaceRef(SPACE),
                                    Set.of(ProviderAgentAdapter.INFER_OPERATION)),
                            DelegationBudget.of(2), now.minusSeconds(1),
                            now.plus(Duration.ofMinutes(10)), "real provider boundary proof"));
            assertEquals(DelegationLeaseService.Outcome.ISSUED, rootDelegation.outcome(),
                    rootDelegation.reasonCode());

            ArtifactEvidenceApplicationService artifacts =
                    new ArtifactEvidenceApplicationService(database);
            ApprovalService approvals = new ApprovalService(database, clock,
                    Duration.ofMinutes(5));
            AdapterExecutionService execution = new AdapterExecutionService(controls,
                    id -> id.equals(EXECUTOR) ? java.util.Optional.of(adapter)
                            : java.util.Optional.empty(), approvals, artifacts, delegations,
                    new UsageFactRepository(database), new ActionLedgerRepository(database, false),
                    new AdapterOperationLedgerRepository(database), clock);
            AdapterExecutionService.ExecutionResult waiting = execution.execute(
                    new AdapterExecutionService.ExecuteCommand(
                            ORG, run.runId(), NODE, new StableId("execute-real-provider-boundary"),
                            Map.of("prompt", "Return one concise sentence confirming the bounded provider run."),
                            new AgentAdapter.Budget(120_000, 1, 8_000),
                            Set.of(ProviderAgentAdapter.INFER_OPERATION), Duration.ofMinutes(5), now,
                            route.decision().instance().agentInstanceId(), delegationId,
                            ApprovalService.LOCAL_OWNER));
            assertEquals("WAITING_APPROVAL", waiting.status(),
                    waiting.code() + ":" + waiting.message());
            assertEquals(0, provider.thinkCalls.get(),
                    "the Provider must not be called before ALLOW_ONCE is consumed");

            AdapterExecutionEvidenceRepository facts = artifacts.executionEvidenceRepository();
            AdapterExecutionEvidenceRepository.ActionFact action = facts.findActions(ORG,
                    run.runId()).stream().findFirst().orElseThrow();
            assertEquals(delegationId, action.delegationId());
            assertEquals(waiting.decisionId(), action.policyDecisionId());
            assertEquals(waiting.decisionId(), action.approvalId());
            assertTrue(approvals.decide(new ApprovalService.DecisionCommand(
                    waiting.decisionId(), ORG, run.runId(),
                    route.decision().instance().agentInstanceId(), action.actionDigest(),
                    "ALLOW_ONCE", "real provider boundary approval", true,
                    "human:real-provider-boundary", ApprovalService.LOCAL_OWNER)).outcome()
                    == ApprovalService.Outcome.ALLOWED_ONCE);

            AdapterExecutionService.ExecutionResult completed = execution.continueAfterApproval(
                    new AdapterExecutionService.ApprovalCommand(waiting.decisionId(), ORG,
                            run.runId(), route.decision().instance().agentInstanceId(),
                            action.actionDigest()));
            assertEquals("COMPLETED", completed.status(),
                    completed.code() + ":" + completed.message());
            assertNotNull(completed.resultId());
            assertFalse(completed.summary().isBlank());
            assertEquals(1, provider.thinkCalls.get(),
                    "the real Provider must be called exactly once after approval");
            ProviderCallContext providerContext = provider.observedContext;
            assertNotNull(providerContext,
                    "the provider call must receive the canonical execution context");
            assertEquals(ORG, providerContext.organizationId());
            assertEquals(run.runId(), providerContext.runId());
            assertEquals(NODE, providerContext.nodeId());
            assertEquals(route.decision().instance().agentInstanceId(),
                    providerContext.agentInstanceId());
            assertEquals(EXECUTOR, providerContext.executorId());
            assertEquals(action.actionId(), providerContext.actionId());
            assertEquals("llm.inference", providerContext.operation());

            AdapterExecutionEvidenceRepository.ExecutionEvidence lineage =
                    facts.findExecutionEvidenceByAction(ORG, run.runId(), action.actionId())
                            .orElseThrow();
            assertEquals(route.decision().decisionId(), lineage.route().routeDecisionId());
            assertEquals(EXECUTOR, lineage.route().executorId());
            assertEquals(route.decision().instance().agentInstanceId(),
                    lineage.route().agentInstanceId());
            assertEquals(delegationId, lineage.action().delegationId());
            assertEquals(waiting.decisionId(), lineage.action().policyDecisionId());
            assertEquals(waiting.decisionId(), lineage.action().approvalId());
            assertEquals(completed.resultId(), lineage.result().resultId());
            assertEquals(EXECUTOR, lineage.result().executorId());
            assertEquals(EvidenceStatus.VERIFIED, artifacts.findEvidenceForRun(ORG, run.runId())
                    .stream().filter(value -> completed.resultId().equals(value.resultId()))
                    .findFirst().orElseThrow().status());

            ActionRecord ledger = new ActionLedgerRepository(database, false)
                    .findByActionId(ORG, run.runId(), action.actionId().value()).orElseThrow();
            assertEquals(ActionLedgerState.COMPLETED, ledger.state());
            assertEquals(completed.resultId().value(), ledger.resultRef());

            UsageFactRepository.UsageFact usage = new UsageFactRepository(database)
                    .findUsage(ORG, run.runId(), completed.resultId()).orElseThrow();
            assertTrue(usage.inputTokens() > 0 || usage.outputTokens() > 0,
                    "the real Provider must report token usage; cost may remain UNKNOWN");
            // A provider that does not report price must remain unknown; this
            // assertion prevents the boundary from inventing a cost.
            assertTrue(usage.cost() == null || usage.currency() != null);
        } finally {
            adapter.close();
        }
    }

    private static boolean realProviderEnabled() {
        return "true".equalsIgnoreCase(System.getProperty("aios.real.provider.run"))
                || "true".equalsIgnoreCase(System.getenv("AIOS_REAL_PROVIDER_RUN"));
    }

    private Map<String, String> dotenvOrEnvironment() throws Exception {
        Path envFile = Path.of(System.getProperty("user.dir"), "..", ".env")
                .toAbsolutePath().normalize();
        if (!Files.exists(envFile)) envFile = Path.of(System.getProperty("user.dir"), ".env")
                .toAbsolutePath().normalize();
        Map<String, String> values = new java.util.LinkedHashMap<>();
        if (Files.exists(envFile)) {
            for (String line : Files.readAllLines(envFile)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int separator = trimmed.indexOf('=');
                if (separator <= 0) continue;
                String key = trimmed.substring(0, separator).trim();
                String value = trimmed.substring(separator + 1).trim();
                if ((value.startsWith("\"") && value.endsWith("\""))
                        || (value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                values.put(key, value);
            }
        }
        System.getenv().forEach(values::putIfAbsent);
        return Map.copyOf(values);
    }

    private static CapabilityRequirement requirement(StableId id, String operation,
                                                       GovernanceLevel governance) {
        return new CapabilityRequirement(id, SchemaVersion.V1_0, Set.of(operation), governance);
    }

    private static ExecutorRouter.RouteRequest routeRequest(String key, StableId runId,
                                                             StableId nodeId, String instanceId,
                                                             String assignmentLeaseId,
                                                             String policyLeaseId) {
        CapabilityRequirement requirement = requirement(CAPABILITY,
                ProviderAgentAdapter.INFER_OPERATION, GovernanceLevel.MANAGED);
        return new ExecutorRouter.RouteRequest(new StableId(key), ORG, MISSION, runId, nodeId,
                PROFILE, new StableId(instanceId), new StableId(assignmentLeaseId),
                new StableId(policyLeaseId), BINDING, SPACE, new PolicySetRef(POLICY, 1),
                ProviderAgentAdapter.INFER_OPERATION, SchemaVersion.V1_0, List.of(requirement),
                Duration.ofMinutes(5), "trace-real-provider-boundary-" + key,
                Instant.now().minusSeconds(2));
    }

    private static final class RecordingPublisher implements com.ouisani.aios.core.controlplane.event.DomainEventPublisher {
        @Override
        public PublishResult publish(com.ouisani.aios.core.controlplane.event.ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "real-provider-test");
        }
    }

    /** Test-only counter; all model work still delegates to the real Provider. */
    private static final class CountingProvider implements LlmProvider {
        private final LlmProvider delegate;
        private final AtomicInteger thinkCalls = new AtomicInteger();
        private volatile ProviderCallContext observedContext;

        private CountingProvider(LlmProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public String name() {
            return delegate.name();
        }

        @Override
        public ComputeCore computeCore() {
            return delegate.computeCore();
        }

        @Override
        public String think(String prompt, String systemPrompt) {
            thinkCalls.incrementAndGet();
            observedContext = LlmCallContext.current().orElse(null);
            return delegate.think(prompt, systemPrompt);
        }

        @Override
        public String thinkWithHistory(List<ChatMessage> messages, String systemPrompt) {
            thinkCalls.incrementAndGet();
            observedContext = LlmCallContext.current().orElse(null);
            return delegate.thinkWithHistory(messages, systemPrompt);
        }

        @Override
        public float[] embed(String text) {
            return delegate.embed(text);
        }

        @Override
        public boolean isAvailable() {
            return delegate.isAvailable();
        }

        @Override
        public java.util.Optional<LlmUsage> lastUsage() {
            return delegate.lastUsage();
        }
    }
}
