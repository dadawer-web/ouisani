package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.a2a.A2aFederation;
import com.ouisani.aios.core.a2a.StructuredA2aRemoteSender;
import com.ouisani.aios.core.controlplane.application.CanonicalWorkflowApplicationService;
import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionService;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterOperationLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceAgentMessageReferenceAuthorizer;
import com.ouisani.aios.core.controlplane.application.ControlPlaneEventQueryService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseAgentMessageAuthorizer;
import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.ExecutorHealthRepository;
import com.ouisani.aios.core.controlplane.application.ExecutorHealthService;
import com.ouisani.aios.core.controlplane.application.ExecutorReplacementService;
import com.ouisani.aios.core.controlplane.application.IncidentRepository;
import com.ouisani.aios.core.controlplane.application.ProviderCircuitIncidentCoordinator;
import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.MissionPlanRepository;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationVersionRepository;
import com.ouisani.aios.core.controlplane.application.OrganizationVersionApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationOperationsQueryService;
import com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.application.RuntimeStateRepository;
import com.ouisani.aios.core.controlplane.application.RunCheckpointRepository;
import com.ouisani.aios.core.controlplane.application.RunContinuationRepository;
import com.ouisani.aios.core.controlplane.application.RunContinuationService;
import com.ouisani.aios.core.controlplane.application.ArtifactMetadataRepository;
import com.ouisani.aios.core.controlplane.application.EvidenceReplayService;
import com.ouisani.aios.core.controlplane.application.RunResumeAuthorizationService;
import com.ouisani.aios.core.controlplane.application.RunResumeLeaseService;
import com.ouisani.aios.core.controlplane.application.RunResumeLeaseConsumptionService;
import com.ouisani.aios.core.controlplane.application.RunResumeRuntimeCallbackBoundary;
import com.ouisani.aios.core.controlplane.application.RunResumeResultService;
import com.ouisani.aios.core.controlplane.application.RunResumeAdapterBridge;
import com.ouisani.aios.core.controlplane.application.RunResumeDispatchQueryService;
import com.ouisani.aios.core.controlplane.application.RunResumeLeaseQueryService;
import com.ouisani.aios.core.controlplane.application.ManualExternalStatusQueryService;
import com.ouisani.aios.core.controlplane.application.MemoryGovernanceService;
import com.ouisani.aios.core.controlplane.application.FileMemoryContentProvider;
import com.ouisani.aios.core.controlplane.application.LegacyMemoryCanonicalGateway;
import com.ouisani.aios.core.controlplane.application.LegacyVersionedMemoryStoreRecallGateway;
import com.ouisani.aios.core.controlplane.application.EvidenceRepository;
import com.ouisani.aios.core.controlplane.application.SqliteMemoryIndexProvider;
import com.ouisani.aios.core.controlplane.application.LocalArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.application.RunExternalStatusPort;
import com.ouisani.aios.core.controlplane.application.SqliteRunControlJournal;
import com.ouisani.aios.core.controlplane.application.UsageFactRepository;
import com.ouisani.aios.core.controlplane.application.WorkflowEnginePort;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.health.HeartbeatWindow;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyPort;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.a2a.SqliteA2aRemoteBoundaryRepository;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.llm.LlmCallGate;
import com.ouisani.aios.core.llm.ProviderCircuitBreaker;
import com.ouisani.aios.core.network.EventBus;
import com.ouisani.aios.core.memory.MemoryManager;
import com.ouisani.aios.core.memory.MemoryLifecycleRuntime;
import com.ouisani.aios.core.memory.providers.MemoryProvider;
import com.ouisani.aios.core.team.FileMailboxBackend;
import com.ouisani.aios.core.team.TeamManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Explicit server composition for the Local Control Plane Alpha slice.
 * No singleton is used for the application services; the server owns one
 * injected composition for its configured database and event publisher.
 */
public final class ControlPlaneGatewayComposition {

    private final SqliteConnectionFactory database;
    private final ActionLedgerRepository actionLedger;
    private final AdapterOperationLedgerRepository adapterOperationLedger;
    private final ExecutorRegistry executorRegistry;
    private final ExecutorHealthRepository executorHealthFacts;
    private final IncidentRepository incidents;
    private final ProviderCircuitBreaker providerCircuits;
    private final ExecutorHealthService executorHealth;
    private final OrganizationApplicationService organizations;
    private final ResourceSpaceApplicationService resources;
    private final MissionApplicationService missions;
    private final PolicyVersionApplicationService policyVersions;
    private final ExecutorRouter router;
    private final CanonicalWorkflowApplicationService workflows;
    private final WorkflowEnginePort workflowEnginePort;
    private final RunApplicationService runControls;
    private final ApprovalService approvals;
    private final DelegationLeaseService delegations;
    private final ExecutorReplacementService executorReplacements;
    private final ArtifactEvidenceApplicationService artifacts;
    private final AdapterExecutionService adapterExecution;
    private final AgentMessageService agentMessages;
    private final StructuredA2aMessageIngress structuredA2aIngress;
    private final StructuredA2aRemoteSender structuredA2aRemoteSender;
    private final WorkflowTaskMessageSender workflowTaskSender;
    private final WorkflowControlMessageSender workflowControlSender;
    private final CanonicalTeamTerminationSender teamTerminationSender;
    private final CanonicalTeamShutdownRequestSender teamShutdownRequestSender;
    private final CanonicalTeamShutdownApprovalSender teamShutdownApprovalSender;
    private final CanonicalTeamShutdownRejectionSender teamShutdownRejectionSender;
    private final SqliteA2aRemoteBoundaryRepository a2aRemoteBoundary;
    private final ControlPlaneEventQueryService events;
    private final OrganizationOperationsQueryService operations;
    private final UsageFactRepository usageFacts;
    private final RunResumeAuthorizationService resumeAuthorizations;
    private final RunResumeLeaseService resumeLeases;
    private final RunResumeLeaseConsumptionService resumeLeaseConsumption;
    private final RunResumeRuntimeCallbackBoundary resumeRuntimeCallbacks;
    private final RunResumeResultService resumeResults;
    private final RunResumeAdapterBridge resumeAdapterBridge;
    private final RunResumeDispatchQueryService resumeDispatches;
    private final RunResumeLeaseQueryService resumeLeaseQuery;
    private final RunContinuationService continuations;
    private final MemoryGovernanceService memoryGovernance;
    private final EvidenceReplayService evidenceReplay;
    private volatile ManualExternalStatusQueryService externalStatusQuery;
    private volatile AutoCloseable externalStatusTransport;
    private volatile LegacyMemoryCanonicalGateway legacyMemoryGateway;
    private volatile LegacyVersionedMemoryStoreRecallGateway legacyVersionedMemoryRecallGateway;
    /**
     * Adapter bindings are owned by this composition, never by a global
     * registry.  The local server starts with an empty map and an embedding
     * composition may mount a real adapter explicitly after it has fixed its
     * ToolSet/endpoint and governance boundary.
     */
    private final ConcurrentMap<StableId, AgentAdapter> adapters;

    private ControlPlaneGatewayComposition(SqliteConnectionFactory database,
                                           ActionLedgerRepository actionLedger,
                                           AdapterOperationLedgerRepository adapterOperationLedger,
                                           ExecutorRegistry executorRegistry,
                                           ExecutorHealthRepository executorHealthFacts,
                                           IncidentRepository incidents,
                                           ProviderCircuitBreaker providerCircuits,
                                           ExecutorHealthService executorHealth,
                                           OrganizationApplicationService organizations,
                                           ResourceSpaceApplicationService resources,
                                           MissionApplicationService missions,
                                           PolicyVersionApplicationService policyVersions,
                                           ExecutorRouter router,
                                           CanonicalWorkflowApplicationService workflows,
                                           WorkflowEnginePort workflowEnginePort,
                                           RunApplicationService runControls,
                                           ApprovalService approvals,
                                           DelegationLeaseService delegations,
                                           ExecutorReplacementService executorReplacements,
                                           ArtifactEvidenceApplicationService artifacts,
                                           AdapterExecutionService adapterExecution,
                                            AgentMessageService agentMessages,
                                            StructuredA2aMessageIngress structuredA2aIngress,
                                            StructuredA2aRemoteSender structuredA2aRemoteSender,
                                            WorkflowTaskMessageSender workflowTaskSender,
                                            WorkflowControlMessageSender workflowControlSender,
                                            CanonicalTeamTerminationSender teamTerminationSender,
                                            CanonicalTeamShutdownRequestSender teamShutdownRequestSender,
                                            CanonicalTeamShutdownApprovalSender teamShutdownApprovalSender,
                                            CanonicalTeamShutdownRejectionSender teamShutdownRejectionSender,
                                            SqliteA2aRemoteBoundaryRepository a2aRemoteBoundary,
                                           ControlPlaneEventQueryService events,
                                           OrganizationOperationsQueryService operations,
                                           UsageFactRepository usageFacts,
                                           RunResumeAuthorizationService resumeAuthorizations,
                                           RunResumeLeaseService resumeLeases,
                                           RunResumeLeaseConsumptionService resumeLeaseConsumption,
                                            RunResumeRuntimeCallbackBoundary resumeRuntimeCallbacks,
                                            RunResumeResultService resumeResults,
                                            RunResumeAdapterBridge resumeAdapterBridge,
                                            RunResumeDispatchQueryService resumeDispatches,
                                            RunResumeLeaseQueryService resumeLeaseQuery,
                                            RunContinuationService continuations,
                                            MemoryGovernanceService memoryGovernance,
                                            EvidenceReplayService evidenceReplay,
                                            ConcurrentMap<StableId, AgentAdapter> adapters) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.actionLedger = Objects.requireNonNull(actionLedger,
                "durable action ledger must not be null");
        this.adapterOperationLedger = Objects.requireNonNull(adapterOperationLedger,
                "durable adapter operation ledger must not be null");
        this.executorRegistry = executorRegistry;
        this.executorHealthFacts = Objects.requireNonNull(executorHealthFacts,
                "executor health repository must not be null");
        this.incidents = Objects.requireNonNull(incidents, "incident repository must not be null");
        this.providerCircuits = Objects.requireNonNull(providerCircuits,
                "provider circuit breaker must not be null");
        this.executorHealth = Objects.requireNonNull(executorHealth,
                "executor health service must not be null");
        this.organizations = organizations;
        this.resources = resources;
        this.missions = missions;
        this.policyVersions = policyVersions;
        this.router = router;
        this.workflows = workflows;
        this.workflowEnginePort = workflowEnginePort;
        this.runControls = runControls;
        this.approvals = approvals;
        this.delegations = delegations;
        this.executorReplacements = Objects.requireNonNull(executorReplacements,
                "executor replacement service must not be null");
        this.artifacts = artifacts;
        this.adapterExecution = adapterExecution;
        this.agentMessages = agentMessages;
        this.structuredA2aIngress = structuredA2aIngress;
        this.structuredA2aRemoteSender = structuredA2aRemoteSender;
        this.workflowTaskSender = workflowTaskSender;
        this.workflowControlSender = workflowControlSender;
        this.teamTerminationSender = Objects.requireNonNull(teamTerminationSender,
                "team termination sender must not be null");
        this.teamShutdownRequestSender = Objects.requireNonNull(teamShutdownRequestSender,
                "team shutdown request sender must not be null");
        this.teamShutdownApprovalSender = Objects.requireNonNull(teamShutdownApprovalSender,
                "team shutdown approval sender must not be null");
        this.teamShutdownRejectionSender = Objects.requireNonNull(teamShutdownRejectionSender,
                "team shutdown rejection sender must not be null");
        this.a2aRemoteBoundary = a2aRemoteBoundary;
        this.events = events;
        this.operations = operations;
        this.usageFacts = usageFacts;
        this.resumeAuthorizations = resumeAuthorizations;
        this.resumeLeases = resumeLeases;
        this.resumeLeaseConsumption = resumeLeaseConsumption;
        this.resumeRuntimeCallbacks = resumeRuntimeCallbacks;
        this.resumeResults = resumeResults;
        this.resumeAdapterBridge = resumeAdapterBridge;
        this.resumeDispatches = resumeDispatches;
        this.resumeLeaseQuery = resumeLeaseQuery;
        this.continuations = Objects.requireNonNull(continuations,
                "continuation service must not be null");
        this.memoryGovernance = Objects.requireNonNull(memoryGovernance,
                "memory governance service must not be null");
        this.evidenceReplay = Objects.requireNonNull(evidenceReplay,
                "evidence replay service must not be null");
        this.adapters = adapters;
    }

    public static ControlPlaneGatewayComposition create(SqliteConnectionFactory database,
                                                        WorkflowEnginePort workflowEngine,
                                                        Clock clock) {
        return create(database, workflowEngine, clock, Map.of(), HeartbeatWindow.defaults());
    }

    /**
     * Creates a composition with explicit adapter bindings.  This overload is
     * used by a real local/embedded deployment to inject adapters; it does not
     * infer an adapter from adapterType and never consults a singleton.
     */
    public static ControlPlaneGatewayComposition create(SqliteConnectionFactory database,
                                                        WorkflowEnginePort workflowEngine,
                                                        Clock clock,
                                                        Map<StableId, AgentAdapter> mountedAdapters) {
        return create(database, workflowEngine, clock, mountedAdapters, HeartbeatWindow.defaults());
    }

    /**
     * Creates a composition with an explicit, validated heartbeat window.
     * Runtime configuration is resolved once by NeuronConfig and injected
     * here; this composition never reads environment variables or system
     * properties itself.
     */
    public static ControlPlaneGatewayComposition create(SqliteConnectionFactory database,
                                                        WorkflowEnginePort workflowEngine,
                                                        Clock clock,
                                                        Map<StableId, AgentAdapter> mountedAdapters,
                                                        HeartbeatWindow heartbeatWindow) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        Objects.requireNonNull(clock, "clock must not be null");
        Objects.requireNonNull(mountedAdapters, "mounted adapter map must not be null");
        Objects.requireNonNull(heartbeatWindow, "heartbeat window must not be null");
        ActionLedgerRepository actionLedger = new ActionLedgerRepository(database);
        AdapterOperationLedgerRepository adapterOperationLedger =
                new AdapterOperationLedgerRepository(database);
        ConcurrentMap<StableId, AgentAdapter> adapters = new ConcurrentHashMap<>();
        mountedAdapters.forEach((id, adapter) -> {
            if (id == null || adapter == null) {
                throw new IllegalArgumentException("mounted adapter bindings must not contain null");
            }
            if (!id.equals(adapter.describe().executorId())) {
                throw new IllegalArgumentException("adapter binding executor identity mismatch");
            }
            adapters.put(id, adapter);
        });
        DomainEventPublisher publisher = new LegacyEventBusAdapter(
                EventBus.instance(), legacyChannels());
        // Establish the durable process boundary before constructing the
        // ApprovalService.  The latter then revokes WAITING/ALLOW_ONCE
        // decisions belonging to PAUSED/INTERRUPTED Runs in the same SQLite
        // fact source; no stale approval can be consumed after restart.
        SqliteRunControlJournal runJournal = new SqliteRunControlJournal(database);
        runJournal.recoverAfterStartup();
        ApprovalService approvals = new ApprovalService(database, clock, Duration.ofMinutes(2));
        DelegationLeaseService delegations = new DelegationLeaseService(database, clock);
        ControlPlaneEventQueryService events = new ControlPlaneEventQueryService(database);
        OrganizationOperationsQueryService operations = new OrganizationOperationsQueryService(
                database, clock);
        UsageFactRepository usageFacts = new UsageFactRepository(database);
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        ExecutorHealthRepository executorHealthFacts = new ExecutorHealthRepository(database);
        IncidentRepository incidents = new IncidentRepository(database);
        RuntimeStateRepository runtimeStates = new RuntimeStateRepository(database);
        ProviderCircuitIncidentCoordinator providerIncidents =
                new ProviderCircuitIncidentCoordinator(incidents, runtimeStates, runJournal,
                        publisher, clock);
        ProviderCircuitBreaker providerCircuits = LlmCallGate.configureDurable(
                database, clock, providerIncidents);
        ExecutorHealthService executorHealth = new ExecutorHealthService(registry,
                executorHealthFacts, incidents, runJournal.runtimeAgentLeases(), publisher, clock,
                heartbeatWindow);
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        ArtifactEvidenceApplicationService artifacts = new ArtifactEvidenceApplicationService(
                database, new LocalArtifactContentVerifier(resources, clock), clock);
        RunResumeAuthorizationService resumeAuthorizations = new RunResumeAuthorizationService(
                database, runJournal, delegations, approvals, resources, clock);
        RunResumeLeaseService resumeLeases = new RunResumeLeaseService(
                database, runJournal, approvals, registry, clock);
        RunResumeLeaseConsumptionService resumeLeaseConsumption =
                new RunResumeLeaseConsumptionService(database, runJournal, clock);
        RunResumeRuntimeCallbackBoundary resumeRuntimeCallbacks =
                new RunResumeRuntimeCallbackBoundary(database, resumeLeaseConsumption);
        RunResumeResultService resumeResults = new RunResumeResultService(
                database, runJournal, clock);
        RunResumeAdapterBridge resumeAdapterBridge = new RunResumeAdapterBridge(
                database, resumeRuntimeCallbacks, resumeResults,
                id -> Optional.ofNullable(adapters.get(id)), clock);
        RunResumeDispatchQueryService resumeDispatches = new RunResumeDispatchQueryService(database);
        RunResumeLeaseQueryService resumeLeaseQuery = new RunResumeLeaseQueryService(database, clock);
        PolicyVersionApplicationService policyVersions = new PolicyVersionApplicationService(
                database, publisher, clock);
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, clock, policyVersions);
        ExecutorRouter router = new ExecutorRouter(registry, organizations, missions,
                resources, publisher, clock, policyVersions);
        CanonicalWorkflowApplicationService workflows = workflowEngine == null ? null
                : new CanonicalWorkflowApplicationService(router, workflowEngine, clock);
        RunApplicationService runControls = new RunApplicationService(router,
                id -> Optional.ofNullable(adapters.get(id)), runJournal, publisher, clock);
        AdapterExecutionService adapterExecution = new AdapterExecutionService(
                runControls, id -> Optional.ofNullable(adapters.get(id)), approvals, artifacts,
                delegations, usageFacts, actionLedger, adapterOperationLedger, clock);
        AgentMessageService agentMessages = new AgentMessageService(
                database,
                new DelegationLeaseAgentMessageAuthorizer(delegations),
                new ArtifactEvidenceAgentMessageReferenceAuthorizer(
                        artifacts, ArtifactEvidenceAgentMessageReferenceAuthorizer.denyMemoryReferences()),
                new LegacyAgentMessageEventAdapter(EventBus.instance()),
                clock);
        StructuredA2aMessageIngress structuredA2aIngress =
                new StructuredA2aMessageIngress(agentMessages, artifacts);
        SqliteA2aRemoteBoundaryRepository a2aRemoteBoundary =
                new SqliteA2aRemoteBoundaryRepository(database);
        A2aFederation.getInstance().configureRemoteBoundary(
                a2aRemoteBoundary, ControlPlaneGatewayComposition::resolveA2aTrustAnchor);
        StructuredA2aRemoteSender structuredA2aRemoteSender = new StructuredA2aRemoteSender(
                A2aFederation.getInstance(), agentMessages, a2aRemoteBoundary, clock);
        A2aFederation.getInstance().configureStructuredA2aRemoteSender(structuredA2aRemoteSender);
        CanonicalTeamRegistryMessageGateway legacyTeamGateway =
                new CanonicalTeamRegistryMessageGateway(
                        com.ouisani.aios.core.team.TeamRegistry.getInstance());
        WorkflowTaskMessageSender workflowTaskSender = new WorkflowTaskMessageSender(
                agentMessages, artifacts, legacyTeamGateway);
        WorkflowControlMessageSender workflowControlSender = new WorkflowControlMessageSender(
                agentMessages, artifacts, legacyTeamGateway, clock);
        CanonicalTeamTerminationSender teamTerminationSender = new CanonicalTeamTerminationSender(
                agentMessages, artifacts, legacyTeamGateway, clock);
        CanonicalTeamShutdownRequestSender teamShutdownRequestSender =
                new CanonicalTeamShutdownRequestSender(
                        agentMessages, artifacts, legacyTeamGateway, clock);
        CanonicalTeamShutdownApprovalSender teamShutdownApprovalSender =
                new CanonicalTeamShutdownApprovalSender(
                        agentMessages, artifacts, legacyTeamGateway, teamTerminationSender, clock);
        CanonicalTeamShutdownRejectionSender teamShutdownRejectionSender =
                new CanonicalTeamShutdownRejectionSender(
                        agentMessages, artifacts, legacyTeamGateway, clock);
        TeamManager.instance().installCanonicalTerminationSender(teamTerminationSender);
        TeamManager.instance().installCanonicalShutdownRequestSender(teamShutdownRequestSender);
        TeamManager.instance().installCanonicalShutdownApprovalSender(teamShutdownApprovalSender);
        TeamManager.instance().installCanonicalShutdownRejectionSender(teamShutdownRejectionSender);
        if (workflowEngine instanceof LegacyWorkflowEngineGateway legacyWorkflow) {
            legacyWorkflow.installCanonicalTaskSender(workflowTaskSender);
            legacyWorkflow.installCanonicalControlSender(workflowControlSender);
        }
        // The canonical continuation service is mounted at the composition
        // boundary.  Until a Runtime implementation is explicitly injected,
        // its rebuild port refuses the operation; this keeps the product
        // fail-closed instead of falling back to the legacy adapter bridge or
        // silently reusing stale leases.
        RunContinuationService continuations = new RunContinuationService(
                new RunContinuationRepository(database),
                new RunCheckpointRepository(database),
                new MissionPlanRepository(database),
                new OrganizationVersionRepository(database),
                new ArtifactMetadataRepository(database),
                actionLedger, incidents, RunContinuationService.refusingRuntime(),
                RunContinuationService.MemoryReferenceValidator.denyUnknown(), clock,
                "continuation-owner-" + java.util.UUID.randomUUID());
        ExecutorReplacementService executorReplacements = new ExecutorReplacementService(
                router, missions, missions.organizationVersions(), policyVersions,
                runtimeStates, runJournal.runtimeAgentLeases(), delegations, actionLedger,
                artifacts.evidenceRepository(), new RunCheckpointRepository(database), runJournal,
                artifacts, clock);
        var databaseParent = database.config().databasePath().toAbsolutePath().normalize().getParent();
        if (databaseParent == null) {
            throw new IllegalArgumentException("SQLite database must have a data-root parent");
        }
        MemoryGovernanceService memoryGovernance = new MemoryGovernanceService(
                database, new FileMemoryContentProvider(databaseParent.resolve("memory-content")),
                new SqliteMemoryIndexProvider(database, clock), MemoryPolicyPort.denyAll(), clock);
        EvidenceReplayService evidenceReplay = new EvidenceReplayService(database, clock);
        return new ControlPlaneGatewayComposition(database, actionLedger, adapterOperationLedger, registry,
                executorHealthFacts, incidents, providerCircuits, executorHealth, organizations, resources,
                missions, policyVersions, router, workflows, workflowEngine, runControls, approvals,
                delegations, executorReplacements, artifacts, adapterExecution, agentMessages, structuredA2aIngress,
                structuredA2aRemoteSender, workflowTaskSender, workflowControlSender,
                teamTerminationSender,
                teamShutdownRequestSender,
                teamShutdownApprovalSender,
                teamShutdownRejectionSender,
                a2aRemoteBoundary,
                events, operations, usageFacts,
                resumeAuthorizations, resumeLeases,
                resumeLeaseConsumption, resumeRuntimeCallbacks, resumeResults, resumeAdapterBridge,
                resumeDispatches, resumeLeaseQuery, continuations, memoryGovernance,
                evidenceReplay, adapters);
    }

    public ExecutorRegistry executorRegistry() {
        return executorRegistry;
    }

    public ExecutorHealthRepository executorHealthFacts() {
        return executorHealthFacts;
    }

    public IncidentRepository incidents() {
        return incidents;
    }

    /** Composition-owned provider/account/model circuit facts. */
    public ProviderCircuitBreaker providerCircuits() {
        return providerCircuits;
    }

    public ExecutorHealthService executorHealth() {
        return executorHealth;
    }

    /** Durable source of truth for governed side-effect claims in this composition. */
    public ActionLedgerRepository actionLedger() {
        return actionLedger;
    }

    /** Durable operation and protocol-run facts for the v1 adapter boundary. */
    public AdapterOperationLedgerRepository adapterOperationLedger() {
        return adapterOperationLedger;
    }

    public OrganizationApplicationService organizations() {
        return organizations;
    }

    public ResourceSpaceApplicationService resources() {
        return resources;
    }

    public MissionApplicationService missions() {
        return missions;
    }

    public OrganizationVersionApplicationService organizationVersions() {
        return missions.organizationVersions();
    }

    public PolicyVersionApplicationService policyVersions() {
        return policyVersions;
    }

    public ExecutorRouter router() {
        return router;
    }

    public CanonicalWorkflowApplicationService workflows() {
        return workflows;
    }

    public WorkflowTaskMessageSender workflowTaskSender() {
        return workflowTaskSender;
    }

    public WorkflowControlMessageSender workflowControlSender() {
        return workflowControlSender;
    }

    /** Canonical TeamManager delete boundary; the legacy signature remains deny-only. */
    public CanonicalTeamTerminationSender teamTerminationSender() {
        return teamTerminationSender;
    }

    /** Canonical TeamManager shutdown-request boundary; legacy calls deny. */
    public CanonicalTeamShutdownRequestSender teamShutdownRequestSender() {
        return teamShutdownRequestSender;
    }

    /** Canonical TeamManager shutdown-approval boundary; legacy calls deny. */
    public CanonicalTeamShutdownApprovalSender teamShutdownApprovalSender() {
        return teamShutdownApprovalSender;
    }

    /** Canonical TeamManager shutdown-rejection boundary; legacy calls deny. */
    public CanonicalTeamShutdownRejectionSender teamShutdownRejectionSender() {
        return teamShutdownRejectionSender;
    }

    /**
     * The server can replace the resolver when real adapters are mounted.
     * Empty resolution is deliberately fail-closed for the legacy experimental
     * composition and never causes a global adapter lookup.
     */
    public RunApplicationService runControls() {
        return runControls;
    }

    /** Mounts one explicitly constructed adapter for its declared Executor. */
    public void mountAdapter(AgentAdapter adapter) {
        Objects.requireNonNull(adapter, "adapter must not be null");
        StableId executorId = adapter.describe().executorId();
        adapters.put(executorId, adapter);
    }

    /** Removes one composition-local adapter binding; no global state is changed. */
    public Optional<AgentAdapter> unmountAdapter(StableId executorId) {
        Objects.requireNonNull(executorId, "executor id must not be null");
        return Optional.ofNullable(adapters.remove(executorId));
    }

    /** Closes only adapters owned by this composition; no global registry is touched. */
    public void closeAdapters() {
        unmountLegacyVersionedMemoryStoreRecallEntry();
        unmountLegacyMemoryManagerEntry();
        unmountStructuredA2aIngress();
        if (workflowEnginePort instanceof LegacyWorkflowEngineGateway legacyWorkflow) {
            legacyWorkflow.clearCanonicalControlSender(workflowControlSender);
            legacyWorkflow.clearCanonicalTaskSender(workflowTaskSender);
        }
        TeamManager.instance().clearCanonicalTerminationSender(teamTerminationSender);
        TeamManager.instance().clearCanonicalShutdownRequestSender(teamShutdownRequestSender);
        TeamManager.instance().clearCanonicalShutdownApprovalSender(teamShutdownApprovalSender);
        TeamManager.instance().clearCanonicalShutdownRejectionSender(teamShutdownRejectionSender);
        A2aFederation.getInstance().clearStructuredA2aRemoteSender(structuredA2aRemoteSender);
        A2aFederation.getInstance().clearRemoteBoundary(a2aRemoteBoundary);
        adapters.values().forEach(adapter -> {
            if (adapter instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception ignored) {
                    // shutdown is best effort; startup diagnostics remain authoritative
                }
            }
        });
        adapters.clear();
        AutoCloseable statusTransport = externalStatusTransport;
        externalStatusTransport = null;
        externalStatusQuery = null;
        if (statusTransport != null) {
            try {
                statusTransport.close();
            } catch (Exception ignored) {
                // shutdown is best effort; no status query is allowed after close
            }
        }
    }

    public Optional<AgentAdapter> adapter(StableId executorId) {
        Objects.requireNonNull(executorId, "executor id must not be null");
        return Optional.ofNullable(adapters.get(executorId));
    }

    /**
     * Mounts an explicitly constructed, read-only external status transport.
     * The route remains unavailable until this method is called; no endpoint
     * or credential is inferred from an adapter registry.
     */
    public synchronized void mountExternalStatusPort(RunExternalStatusPort port) {
        Objects.requireNonNull(port, "external status port must not be null");
        AutoCloseable previous = externalStatusTransport;
        externalStatusTransport = port instanceof AutoCloseable closeable ? closeable : null;
        externalStatusQuery = new ManualExternalStatusQueryService(
                database, port, Clock.systemUTC());
        if (previous != null && previous != port) {
            try {
                previous.close();
            } catch (Exception ignored) {
                // replacing an optional transport is best effort
            }
        }
    }

    /** Read-only query service, absent when no external status transport is configured. */
    public Optional<ManualExternalStatusQueryService> externalStatusQuery() {
        return Optional.ofNullable(externalStatusQuery);
    }

    /** Explicit startup handshake view used by launch diagnostics and tests. */
    public Map<StableId, AdapterHandshake> adapterHandshakes(Instant observedAt) {
        Objects.requireNonNull(observedAt, "handshake timestamp must not be null");
        Map<StableId, AdapterHandshake> result = new java.util.LinkedHashMap<>();
        adapters.forEach((id, adapter) -> {
            AgentAdapter.AdapterDescription description = adapter.describe();
            AgentAdapter.AdapterHealth health = adapter.health(observedAt);
            result.put(id, new AdapterHandshake(id, description.adapterType(),
                    description.protocolVersion().toString(), description.governanceLevel().name(),
                    health.state().name(), health.message()));
        });
        return Map.copyOf(result);
    }

    public ApprovalService approvals() {
        return approvals;
    }

    public DelegationLeaseService delegations() {
        return delegations;
    }

    /** Durable fail-closed Executor replacement boundary. */
    public ExecutorReplacementService executorReplacements() {
        return executorReplacements;
    }

    public ArtifactEvidenceApplicationService artifacts() {
        return artifacts;
    }

    /** Read-only Run replay and deterministic export boundary. */
    public EvidenceReplayService evidenceReplay() {
        return evidenceReplay;
    }

    public AdapterExecutionService adapterExecution() {
        if (adapterExecution == null) {
            throw new IllegalStateException("adapter execution service is not mounted");
        }
        return adapterExecution;
    }

    /**
     * Explicit host boundary for the optional LangGraph governed-tool node.
     * The caller must still supply a fixed Tool and complete canonical facts;
     * this method never mounts a framework registry or an implicit tool set.
     */
    public LangGraphToolGateway langGraphToolGateway() {
        return new LangGraphToolGateway(ActionGate.instance(), delegations, actionLedger,
                artifacts.executionEvidenceRepository(), Clock.systemUTC());
    }

    /** Canonical structured message application service used by A2A ingress. */
    public AgentMessageService agentMessages() {
        return agentMessages;
    }

    /**
     * Creates the optional cross-process file projection for this composition.
     * It is never mounted by the default local profile; callers must provide
     * an explicit data-root backend and invoke publish/drain themselves.
     */
    public CanonicalFileMailboxProjection fileMailboxProjection(FileMailboxBackend transport) {
        return new CanonicalFileMailboxProjection(agentMessages, transport, Clock.systemUTC());
    }

    public SqliteA2aRemoteBoundaryRepository a2aRemoteBoundary() {
        return a2aRemoteBoundary;
    }

    /** Canonical-only outbound remote A2A sender. */
    public StructuredA2aRemoteSender structuredA2aRemoteSender() {
        return structuredA2aRemoteSender;
    }

    /**
     * Mounts this composition's structured A2A ingress explicitly. The legacy
     * federation remains only a transport boundary; action-bearing messages
     * still pass the injected AgentMessageService validators and repository.
     */
    public synchronized void mountStructuredA2aIngress() {
        A2aFederation.getInstance().configureStructuredMessageIngress(structuredA2aIngress);
    }

    /** Clears this composition's hook without clearing a newer composition. */
    public synchronized void unmountStructuredA2aIngress() {
        A2aFederation.getInstance().clearStructuredMessageIngress(structuredA2aIngress);
    }

    private static String resolveA2aTrustAnchor(String reference) {
        if (reference == null || reference.isBlank()) return null;
        String key = reference.startsWith("env:") ? reference.substring(4) : reference;
        if (key.isBlank()) return null;
        return System.getenv(key);
    }

    public ControlPlaneEventQueryService events() {
        return events;
    }

    public OrganizationOperationsQueryService operations() {
        return operations;
    }

    public UsageFactRepository usageFacts() {
        return usageFacts;
    }

    /** Explicit manual continuation gate; it never starts an adapter itself. */
    public RunResumeAuthorizationService resumeAuthorizations() {
        return resumeAuthorizations;
    }

    /** Issues only a fresh, bounded read-only Resume lease; it never starts an adapter. */
    public RunResumeLeaseService resumeLeases() {
        return resumeLeases;
    }

    /** Consumes a Resume lease exactly once; no adapter is invoked by this gate. */
    public RunResumeLeaseConsumptionService resumeLeaseConsumption() {
        return resumeLeaseConsumption;
    }

    /** Admits only an explicitly authorized, one-shot read-only Resume callback. */
    public RunResumeRuntimeCallbackBoundary resumeRuntimeCallbacks() {
        return resumeRuntimeCallbacks;
    }

    /** Records only the bounded result of an already admitted read-only Resume callback. */
    public RunResumeResultService resumeResults() {
        return resumeResults;
    }

    /** Explicit manual bridge for an adapter that proves read-only Resume support. */
    public RunResumeAdapterBridge resumeAdapterBridge() {
        return resumeAdapterBridge;
    }

    /** Read-only view of pending and explicitly IN_DOUBT Adapter dispatches. */
    public RunResumeDispatchQueryService resumeDispatches() {
        return resumeDispatches;
    }

    /** Read-only view of Resume/Assignment Lease invalidation after restart. */
    public RunResumeLeaseQueryService resumeLeaseQuery() {
        return resumeLeaseQuery;
    }

    /**
     * Canonical explicit continuation gate.  It invalidates stale facts and
     * requires an injected RuntimeRebuilder before any new execution can be
     * admitted; the default composition therefore remains fail-closed.
     */
    public RunContinuationService continuations() {
        return continuations;
    }

    /** Durable organization-scoped Memory governance boundary. */
    public MemoryGovernanceService memoryGovernance() {
        return memoryGovernance;
    }

    /**
     * Mounts the exact legacy {@code MemoryLifecycleRuntime#recall} entry on
     * the canonical metadata/evidence services.  Once mounted, the runtime
     * does not initialize or read the process-local VersionedMemoryStore
     * recall path; missing scope or provenance is returned as a denial/gap.
     */
    public synchronized void mountLegacyVersionedMemoryStoreRecallEntry() {
        unmountLegacyVersionedMemoryStoreRecallEntry();
        LegacyVersionedMemoryStoreRecallGateway gateway =
                new LegacyVersionedMemoryStoreRecallGateway(
                        memoryGovernance, new EvidenceRepository(database));
        MemoryLifecycleRuntime.configureCanonicalRecallGateway(gateway);
        legacyVersionedMemoryRecallGateway = gateway;
    }

    /** Unmounts only this composition's VersionedMemoryStore recall adapter. */
    public synchronized void unmountLegacyVersionedMemoryStoreRecallEntry() {
        LegacyVersionedMemoryStoreRecallGateway gateway =
                legacyVersionedMemoryRecallGateway;
        legacyVersionedMemoryRecallGateway = null;
        if (gateway != null) MemoryLifecycleRuntime.clearCanonicalRecallGateway(gateway);
    }

    /**
     * Mounts the one migrated {@code MemoryManager} agent-scoped syscall entry
     * for this composition.  The selected legacy provider is only a body
     * connector; canonical metadata and scope remain SQLite facts owned here.
     */
    public synchronized void mountLegacyMemoryManagerEntry(MemoryProvider bodyProvider,
                                                            Clock clock) {
        Objects.requireNonNull(bodyProvider, "legacy memory body provider must not be null");
        Objects.requireNonNull(clock, "memory gateway clock must not be null");
        unmountLegacyMemoryManagerEntry();
        LegacyMemoryCanonicalGateway gateway = new LegacyMemoryCanonicalGateway(
                memoryGovernance, LegacyMemoryCanonicalGateway.from(bodyProvider),
                new EvidenceRepository(database), clock);
        MemoryManager.getInstance().configureCanonicalGateway(gateway);
        legacyMemoryGateway = gateway;
    }

    /** Unmounts only this composition's gateway; a newer composition is preserved. */
    public synchronized void unmountLegacyMemoryManagerEntry() {
        LegacyMemoryCanonicalGateway gateway = legacyMemoryGateway;
        legacyMemoryGateway = null;
        if (gateway != null) MemoryManager.getInstance().clearCanonicalGateway(gateway);
    }

    private static Map<ControlPlaneEvent.Type, String> legacyChannels() {
        EnumMap<ControlPlaneEvent.Type, String> channels =
                new EnumMap<>(ControlPlaneEvent.Type.class);
        for (ControlPlaneEvent.Type type : ControlPlaneEvent.Type.values()) {
            channels.put(type, "sys.controlplane.events");
        }
        return Map.copyOf(channels);
    }

    public record AdapterHandshake(StableId executorId, String adapterType,
                                   String protocolVersion, String governanceLevel,
                                   String healthState, String healthMessage) {
    }
}
