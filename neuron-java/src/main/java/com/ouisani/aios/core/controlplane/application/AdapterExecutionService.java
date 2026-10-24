package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.operation.CanonicalGovernanceContext;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

/**
 * The explicit Local Alpha execution boundary.
 *
 * <p>A route is an authorization fact, not an instruction to execute.  This
 * service is the only new application service that turns a persisted route
 * into an injected Adapter start.  It polls a run-scoped event stream, turns
 * a high-risk ActionRequest into the persistent ApprovalService record and
 * only asks the adapter for its result after an ALLOW_ONCE approval has been
 * consumed.  The service owns no global registry and no worker thread; a
 * caller can safely retry the same command.</p>
 *
 * <p>For an external HTTP adapter this is the honest MANAGED boundary: the
 * reference endpoint must hold the action until the result request.  An
 * external provider that executes before Neuron receives the ActionRequest
 * remains MANAGED and is never reported as GOVERNED.</p>
 */
public final class AdapterExecutionService {

    private final RunApplicationService runs;
    private final Function<StableId, Optional<AgentAdapter>> adapters;
    private final ApprovalService approvals;
    private final ArtifactEvidenceApplicationService artifacts;
    private final DelegationLeaseService delegations;
    private final UsageFactRepository usageFacts;
    /** The composition-owned durable claim source for real side effects. */
    private final ActionLedgerRepository actionLedger;
    /** The composition-owned v1 operation boundary and canonical evidence bridge. */
    private final AdapterOperationLedgerRepository operationLedger;
    private final Clock clock;
    private final ConcurrentMap<StableId, ExecutionRecord> commands = new ConcurrentHashMap<>();
    private final ConcurrentMap<StableId, PendingAction> pending = new ConcurrentHashMap<>();

    public AdapterExecutionService(
            RunApplicationService runs,
            Function<StableId, Optional<AgentAdapter>> adapters,
            ApprovalService approvals,
            ArtifactEvidenceApplicationService artifacts,
            Clock clock) {
        this(runs, adapters, approvals, artifacts, null, null, null, null, clock);
    }

    public AdapterExecutionService(
            RunApplicationService runs,
            Function<StableId, Optional<AgentAdapter>> adapters,
            ApprovalService approvals,
            ArtifactEvidenceApplicationService artifacts,
            DelegationLeaseService delegations,
            Clock clock) {
        this(runs, adapters, approvals, artifacts, delegations, null, null, null, clock);
    }

    public AdapterExecutionService(
            RunApplicationService runs,
            Function<StableId, Optional<AgentAdapter>> adapters,
            ApprovalService approvals,
            ArtifactEvidenceApplicationService artifacts,
            DelegationLeaseService delegations,
            UsageFactRepository usageFacts,
            Clock clock) {
        this(runs, adapters, approvals, artifacts, delegations, usageFacts, null, null, clock);
    }

    /**
     * Full production boundary.  The two ledger repositories are injected from
     * one {@link ControlPlaneGatewayComposition}; no repository or global
     * registry is created by the execution service itself.
     */
    public AdapterExecutionService(
            RunApplicationService runs,
            Function<StableId, Optional<AgentAdapter>> adapters,
            ApprovalService approvals,
            ArtifactEvidenceApplicationService artifacts,
            DelegationLeaseService delegations,
            UsageFactRepository usageFacts,
            ActionLedgerRepository actionLedger,
            AdapterOperationLedgerRepository operationLedger,
            Clock clock) {
        this.runs = Objects.requireNonNull(runs, "run control service must not be null");
        this.adapters = Objects.requireNonNull(adapters, "adapter resolver must not be null");
        this.approvals = Objects.requireNonNull(approvals, "approval service must not be null");
        this.artifacts = Objects.requireNonNull(artifacts, "artifact service must not be null");
        this.delegations = delegations;
        this.usageFacts = usageFacts;
        this.actionLedger = actionLedger;
        this.operationLedger = operationLedger;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Starts the adapter bound to the already-created route. */
    public ExecutionResult execute(ExecuteCommand command) {
        Objects.requireNonNull(command, "adapter execute command must not be null");
        ExecutionRecord previous = commands.get(command.idempotencyKey());
        if (previous != null) {
            if (previous.command().equals(command)) return previous.result().asIdempotent();
            return ExecutionResult.rejected("EXECUTION_IDEMPOTENCY_CONFLICT",
                    "idempotency key belongs to another execution command");
        }

        RunApplicationService.RunSnapshot snapshot = runs.snapshot(
                command.organizationId(), command.runId()).orElse(null);
        if (snapshot == null) return remember(command,
                ExecutionResult.rejected("RUN_NOT_FOUND", "run is not registered"));
        RunApplicationService.NodeSnapshot node = snapshot.nodes().get(command.nodeId());
        if (node == null || node.executorId() == null || node.agentInstanceId() == null
                || node.assignmentLeaseId() == null || node.policyLeaseId() == null) {
            return remember(command, ExecutionResult.rejected("NODE_NOT_ROUTED",
                    "node must have a current AgentInstance and Lease"));
        }
        ExecutorRouter.RouteDecision decision = runs.currentRoute(
                command.organizationId(), command.runId(), command.nodeId()).orElse(null);
        if (decision == null) return remember(command,
                ExecutionResult.rejected("ROUTE_NOT_FOUND", "current route is not available"));
        if (!node.executorId().equals(decision.registration().executorId())) {
            return remember(command, ExecutionResult.rejected("ROUTE_IDENTITY_MISMATCH",
                    "run snapshot and route identity differ"));
        }
        if (!command.agentInstanceId().equals(decision.instance().agentInstanceId())) {
            return remember(command, ExecutionResult.rejected("AGENT_INSTANCE_MISMATCH",
                    "execution command does not match the current AgentInstance"));
        }
        if (delegations == null || command.delegationId() == null) {
            return remember(command, ExecutionResult.rejected("DELEGATION_REQUIRED",
                    "execution requires a persisted delegation lease"));
        }
        DelegationLeaseService.ValidationResult delegationReference =
                delegations.validateDelegationReference(command.organizationId(), command.runId(),
                        command.agentInstanceId(), command.delegationId());
        if (!delegationReference.allowed()) {
            return remember(command, ExecutionResult.rejected(delegationReference.reasonCode(),
                    "delegation chain is not valid for this run"));
        }
        AgentAdapter adapter = adapters.apply(decision.registration().executorId()).orElse(null);
        if (adapter == null) return remember(command,
                ExecutionResult.rejected("ADAPTER_NOT_BOUND", "no explicit adapter is bound to the executor"));

        try {
            artifacts.executionEvidenceRepository().recordRoute(routeFact(decision));
        } catch (RuntimeException failure) {
            return remember(command, ExecutionResult.rejected("ROUTE_FACT_WRITE_FAILED",
                    "route evidence fact could not be persisted"));
        }

        RunApplicationService.NodeIdentity identity = identity(decision);
        RunApplicationService.CommandResult started = runs.markStarted(identity);
        if (started.outcome() == RunApplicationService.Outcome.REJECTED) {
            return remember(command, ExecutionResult.rejected(started.reasonCode(), started.message()));
        }

        AgentAdapter.StartRequest request = new AgentAdapter.StartRequest(
                command.idempotencyKey(), command.runId(), decision.assignment(),
                decision.assignmentLease(), decision.instance(), command.budget(),
                new AgentAdapter.ResourceScope(decision.request().resourceSpaceId()
                        .equals(decision.policyLease().resourceSpace().resourceSpaceId())
                        ? decision.policyLease().resourceSpace()
                        : new ResourceSpaceRef(decision.request().resourceSpaceId()),
                        decision.policyLease().policySet(), command.permissions()),
                command.inputs(), command.requestedAt(), command.nodeId());
        AgentAdapter.StartResult adapterStart;
        try {
            adapterStart = adapter.start(request);
        } catch (RuntimeException failure) {
            return remember(command, ExecutionResult.rejected("ADAPTER_START_FAILED",
                    "adapter start was rejected"));
        }
        if (adapterStart == null || !adapterStart.accepted()) {
            String code = adapterStart == null || adapterStart.error() == null
                    ? "ADAPTER_START_REJECTED" : adapterStart.error().code();
            return remember(command, ExecutionResult.rejected(code, "adapter start was rejected"));
        }

        List<AgentAdapter.AdapterEvent> events;
        try {
            events = adapter.events(command.runId(), AgentAdapter.EventCursor.initial());
        } catch (RuntimeException failure) {
            return remember(command, ExecutionResult.rejected("ADAPTER_EVENTS_FAILED",
                    "adapter events were rejected"));
        }
        AgentAdapter.ActionRequest action = events.stream()
                .map(AgentAdapter.AdapterEvent::actionRequest)
                .filter(Objects::nonNull)
                .findFirst().orElse(null);
        if (action == null) {
            return remember(command, ExecutionResult.rejected("ACTION_REQUEST_MISSING",
                    "adapter execution must expose a structured ActionRequest"));
        }
        DelegationLeaseService.ValidationResult actionDelegation =
                delegations.validateAction(new DelegationLeaseService.ActionContext(
                        command.organizationId(), command.runId(), command.agentInstanceId(),
                        command.delegationId(), action.capabilityId().value(),
                        delegationScope(decision, action)));
        if (!actionDelegation.allowed()) {
            return remember(command, ExecutionResult.rejected(actionDelegation.reasonCode(),
                    "delegation does not authorize this ActionRequest"));
        }
        RunApplicationService.CommandResult bound = runs.bindAction(
                new RunApplicationService.ActionBinding(command.organizationId(),
                        command.runId(), command.nodeId(), identity, action.actionDigest()));
        if (bound.outcome() == RunApplicationService.Outcome.REJECTED) {
            return remember(command, ExecutionResult.rejected(bound.reasonCode(), bound.message()));
        }
        if (!isReadOnly(action)) {
            PendingAction pendingAction = requestApproval(command, decision, action);
            if (pendingAction == null) {
                return remember(command, ExecutionResult.rejected("APPROVAL_REQUEST_REJECTED",
                        "approval request was rejected"));
            }
            pending.put(pendingAction.decisionId(), pendingAction);
            return remember(command, ExecutionResult.waiting(pendingAction.decisionId(),
                    "WAITING_FOR_APPROVAL"));
        }

        StableId readPolicyDecisionId = recordReadPolicyDecision(command, decision, action);
        PendingAction readAction = readPolicyDecisionId == null ? null : recordActionFact(
                command, decision, action, readPolicyDecisionId, null);
        if (readAction == null) {
            return remember(command, ExecutionResult.rejected("EXECUTION_FACT_WRITE_FAILED",
                    "action or policy evidence fact could not be persisted"));
        }
        if (!consumeDelegation(command, action)) {
            return remember(command, ExecutionResult.rejected("DELEGATION_CONSUME_REJECTED",
                    "delegation budget could not be consumed"));
        }
        CanonicalExecutionPreparation preparation = prepareCanonicalExecution(readAction);
        if (!preparation.accepted()) {
            return remember(command, preparation.rejection());
        }
        if (preparation.replayedResult() != null) {
            return remember(command, preparation.replayedResult());
        }
        return remember(command, writeback(command, decision, adapter, readAction, preparation));
    }

    /**
     * Converts the structured ActionRequest observed from the real adapter
     * run into the canonical execution boundary.  The adapter is started
     * before this point only as a hold/preflight operation: no governed result
     * request is made until the durable Action claim and, for a risky action,
     * the consumed approval have both been verified.
     */
    private CanonicalExecutionPreparation prepareCanonicalExecution(PendingAction action) {
        Objects.requireNonNull(action, "pending action must not be null");
        ActionLedgerRepository.ClaimResult claim = null;
        if (actionLedger != null) {
            try {
                claim = actionLedger.claim(new ActionLedgerRepository.ClaimCommand(
                        action.action().actionId().value(),
                        action.action().idempotencyKey().value(),
                        action.action().actionDigest(),
                        action.command().organizationId(), action.command().runId(),
                        action.command().nodeId(), action.decision().instance().agentInstanceId(),
                        action.decision().registration().executorId(), action.delegationId(),
                        action.policyDecisionId(), action.approvalId(), action.action().operation(),
                        action.action().capabilityId().value(), action.resourceTarget(), 1,
                        action.command().requestedAt()));
            } catch (RuntimeException failure) {
                return CanonicalExecutionPreparation.rejected(
                        "ACTION_CLAIM_FAILED", "canonical Action could not be claimed");
            }
            if (claim.outcome() != ActionLedgerRepository.ClaimOutcome.CLAIMED) {
                if (claim.outcome() == ActionLedgerRepository.ClaimOutcome.REPLAY
                        && claim.record() != null
                        && claim.record().state().name().equals("COMPLETED")
                        && claim.record().resultRef() != null) {
                    return CanonicalExecutionPreparation.replayed(
                            ExecutionResult.completed(new StableId(claim.record().resultRef()),
                                    "SUCCEEDED", "canonical Action already completed", List.of()));
                }
                return CanonicalExecutionPreparation.rejected(
                        claim.reasonCode(), "canonical Action is not executable");
            }
        }

        CanonicalGovernanceContext context;
        try {
            context = canonicalContext(action);
        } catch (RuntimeException invalid) {
            markActionInDoubt(new CanonicalExecutionPreparation(true, "CANONICAL_CONTEXT_INVALID",
                    null, claim, null, null, null), "CANONICAL_CONTEXT_INVALID");
            return CanonicalExecutionPreparation.rejected(
                    "CANONICAL_CONTEXT_INVALID", "canonical governance references are invalid");
        }
        if (action.approvalId() != null && context == null) {
            markActionInDoubt(new CanonicalExecutionPreparation(true, "CANONICAL_CONTEXT_MISSING",
                    null, claim, null, null, null), "CANONICAL_CONTEXT_MISSING");
            return CanonicalExecutionPreparation.rejected(
                    "CANONICAL_CONTEXT_MISSING", "approved action is missing canonical governance context");
        }

        String operationId = null;
        if (operationLedger != null) {
            try {
                AdapterOperationLedgerRepository.StartWrite started = operationLedger.start(
                        new AdapterOperationLedgerRepository.StartCommand(
                                action.command().organizationId(), action.command().runId(),
                                action.decision().registration().executorId(),
                                action.command().nodeId(), action.decision().instance().agentProfileId(),
                                action.decision().instance().agentInstanceId(),
                                action.decision().assignment().assignmentId(),
                                action.decision().assignmentLease().leaseId(),
                                action.decision().policyLease().resourceSpace().resourceSpaceId(),
                                action.decision().policyLease().policySet().policySetId(),
                                "adapter-execution-start-" + action.command().idempotencyKey().value(),
                                action.decision().request().traceId(),
                                "adapter-execution-" + action.command().idempotencyKey().value(),
                                operationDigest(action, context), true,
                                operationStartResponse(action, context), null,
                                List.of(new AdapterOperationLedgerRepository.EventSpec(
                                                "ACTION_AUTHORIZED", "RUNNING",
                                                "canonical action authorization accepted"),
                                        new AdapterOperationLedgerRepository.EventSpec(
                                                "ACTION_EXECUTING", "RUNNING",
                                                "adapter result boundary opened")),
                                clock.instant(), context));
                if (!"LINKED".equals(started.canonicalLinkStatus())) {
                    markActionInDoubt(new CanonicalExecutionPreparation(true,
                            "CANONICAL_RUN_NOT_LINKED", null, claim, context, started.operationId(),
                            null), "CANONICAL_RUN_NOT_LINKED");
                    return CanonicalExecutionPreparation.rejected(
                            "CANONICAL_RUN_NOT_LINKED", "adapter operation is not linked to the canonical Run");
                }
                operationId = started.operationId();
            } catch (RuntimeException failure) {
                markActionInDoubt(new CanonicalExecutionPreparation(true,
                        "CANONICAL_OPERATION_START_REJECTED", null, claim, context, null, null),
                        "CANONICAL_OPERATION_START_REJECTED");
                return CanonicalExecutionPreparation.rejected(
                        "CANONICAL_OPERATION_START_REJECTED",
                        "canonical adapter operation was rejected before the result request");
            }
        }
        return CanonicalExecutionPreparation.accepted(claim, context, operationId);
    }

    private CanonicalGovernanceContext canonicalContext(PendingAction action) {
        // A read-only policy decision has no Approval by design.  Returning
        // null keeps that distinction visible as EVIDENCE_GAP in the v1 ledger
        // instead of manufacturing a fake approval reference.
        if (action.approvalId() == null) return null;
        return new CanonicalGovernanceContext(action.action().actionId(),
                action.action().actionDigest(), action.delegationId(),
                action.policyDecisionId(), action.approvalId());
    }

    private Map<String, Object> operationStartResponse(PendingAction action,
                                                       CanonicalGovernanceContext context) {
        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("runId", action.command().runId().value());
        response.put("nodeId", action.command().nodeId().value());
        response.put("status", "RUNNING");
        response.put("actionId", action.action().actionId().value());
        response.put("actionDigest", action.action().actionDigest());
        response.put("routeDecisionId", action.routeDecisionId().value());
        response.put("governanceContextStatus", context == null ? "EVIDENCE_GAP" : "VERIFIED");
        if (context != null) response.put("governanceContextDigest", context.digest());
        return response;
    }

    private String operationDigest(PendingAction action, CanonicalGovernanceContext context) {
        String value = action.command().organizationId().value() + "|"
                + action.command().runId().value() + "|"
                + action.command().nodeId().value() + "|"
                + action.action().actionId().value() + "|"
                + action.action().actionDigest() + "|"
                + (context == null ? "EVIDENCE_GAP" : context.digest());
        return sha256(value);
    }

    /** Consumes the one-time approval and writes the adapter result exactly once. */
    public ExecutionResult continueAfterApproval(ApprovalCommand command) {
        Objects.requireNonNull(command, "approval continuation command must not be null");
        PendingAction action = pending.get(command.decisionId());
        if (action == null) return ExecutionResult.rejected("APPROVAL_EXECUTION_NOT_FOUND",
                "no pending adapter action is bound to this approval");
        if (!action.command().organizationId().equals(command.organizationId())
                || !action.command().runId().equals(command.runId())
                || !action.action().actionDigest().equals(command.actionDigest())
                || !action.command().agentInstanceId().equals(command.agentInstanceId())) {
            return ExecutionResult.rejected("APPROVAL_BINDING_MISMATCH",
                    "approval does not match the pending adapter action");
        }
        ApprovalService.ConsumeCommand consume = new ApprovalService.ConsumeCommand(
                command.decisionId(), command.organizationId(), command.runId(),
                command.agentInstanceId(), action.action().actionId(), command.actionDigest(),
                action.delegationId(), action.policySet(), action.action().capabilityId().value(),
                action.resourceSpace(), true, action.identityChain(),
                action.resourceTarget(), action.requester(), action.requiredApproverRole(),
                safeActionSummary(action.action()));
        if (approvals.consume(consume).outcome()
                != PolicyDecisionRepository.ConsumeOutcome.ALLOWED) {
            return ExecutionResult.rejected("APPROVAL_NOT_CONSUMABLE",
                    "ALLOW_ONCE approval was not consumable");
        }
        if (!consumeDelegation(action.command(), action.action())) {
            pending.remove(command.decisionId(), action);
            ExecutionResult rejected = recordRejectedEvidence(action, "DELEGATION_CONSUME_REJECTED");
            commands.put(action.command().idempotencyKey(), new ExecutionRecord(
                    action.command(), rejected));
            return rejected;
        }
        pending.remove(command.decisionId(), action);
        CanonicalExecutionPreparation preparation = prepareCanonicalExecution(action);
        if (!preparation.accepted()) {
            ExecutionResult rejected = recordRejectedEvidence(action, preparation.reasonCode());
            commands.put(action.command().idempotencyKey(), new ExecutionRecord(
                    action.command(), rejected));
            return rejected;
        }
        if (preparation.replayedResult() != null) {
            commands.put(action.command().idempotencyKey(), new ExecutionRecord(
                    action.command(), preparation.replayedResult()));
            return preparation.replayedResult();
        }
        AgentAdapter adapter = adapters.apply(action.decision().registration().executorId()).orElse(null);
        if (adapter == null) return ExecutionResult.rejected("ADAPTER_NOT_BOUND",
                "no explicit adapter is bound to the executor");
        ExecutionResult completed = writeback(action.command(), action.decision(), adapter, action,
                preparation);
        commands.put(action.command().idempotencyKey(),
                new ExecutionRecord(action.command(), completed));
        return completed;
    }

    /** Deny never calls the adapter result endpoint and therefore cannot create a side effect. */
    public ExecutionResult deny(StableId decisionId) {
        PendingAction action = pending.remove(decisionId);
        if (action == null) return ExecutionResult.rejected("APPROVAL_EXECUTION_NOT_FOUND",
                "no pending adapter action is bound to this approval");
        ExecutionResult denied = ExecutionResult.rejected("APPROVAL_DENIED",
                "approval denied; no result was requested");
        ExecutionResult evidenceResult = recordRejectedEvidence(action, "APPROVAL_DENIED");
        commands.put(action.command().idempotencyKey(), new ExecutionRecord(action.command(), denied));
        return evidenceResult.status().equals("COMPLETED") ? denied : evidenceResult;
    }

    private PendingAction requestApproval(ExecuteCommand command,
                                          ExecutorRouter.RouteDecision decision,
                                          AgentAdapter.ActionRequest action) {
        // Keep the readable legacy id when it fits, but bound the generated
        // identifier for long externally supplied Run/Node/Action ids.  A
        // long id must not turn a valid approval request into an uncaught
        // StableId constructor failure.
        String readableDecisionId = "decision-" + command.runId().value()
                + "-" + command.nodeId().value() + "-" + action.actionId().value();
        StableId decisionId = readableDecisionId.length() <= 128
                ? new StableId(readableDecisionId)
                : new StableId("decision-" + sha256(command.runId().value() + "|"
                        + command.nodeId().value() + "|" + action.actionId().value())
                        .substring("sha256:".length()));
        String identityChain = identityChain(decision);
        String resourceTarget = resourceTarget(decision, action);
        String requester = "agent-instance:" + decision.instance().agentInstanceId().value();
        ApprovalService.ServiceResult<com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest> result =
                approvals.request(new ApprovalService.RequestCommand(
                        decisionId, command.organizationId(), command.runId(),
                        decision.instance().agentInstanceId(), action.actionId(), action.actionDigest(),
                        safeActionSummary(action), RiskLevel.HIGH,
                        command.delegationId(),
                        decision.policyLease().policySet(), "adapter-action-approval",
                        action.capabilityId().value(), decision.policyLease().resourceSpace(),
                        command.approvalTtl(), identityChain, resourceTarget, requester,
                        command.requiredApproverRole()));
        if (result.value() == null) return null;
        return recordActionFact(command, decision, action, decisionId, decisionId,
                identityChain, resourceTarget, requester, command.requiredApproverRole());
    }

    private ExecutionResult writeback(ExecuteCommand command,
                                       ExecutorRouter.RouteDecision decision,
                                       AgentAdapter adapter,
                                       PendingAction action,
                                       CanonicalExecutionPreparation preparation) {
        AgentAdapter.AdapterResult result;
        try {
            // Pass the verified canonical context through the result boundary.
            // Legacy adapters inherit the compatibility overload; adapters
            // that defer an external operation (for example a provider call)
            // can therefore fail closed until Action/Delegation/Policy/
            // Approval have all been resolved by this service.
            result = adapter.result(command.runId(), preparation.context());
        } catch (RuntimeException failure) {
            markActionInDoubt(preparation, "ADAPTER_RESULT_FAILED");
            return ExecutionResult.rejected("ADAPTER_RESULT_FAILED", "adapter result was rejected");
        }
        if (result == null) {
            markActionInDoubt(preparation, "ADAPTER_RESULT_INVALID");
            return ExecutionResult.rejected("ADAPTER_RESULT_INVALID", "adapter returned no result");
        }
        if (result.status() == AgentAdapter.ResultStatus.RUNNING) {
            return ExecutionResult.started("ADAPTER_RESULT_PENDING");
        }
        StableId resultId = new StableId("result-" + command.runId().value()
                + "-" + action.action().actionId().value());
        String resultSummary = EvidenceSanitizer.redact(
                result.summary() == null ? "" : result.summary());
        if (resultSummary.isBlank()) resultSummary = "adapter result status=" + result.status().name();
        try {
            artifacts.executionEvidenceRepository().recordResult(
                    new AdapterExecutionEvidenceRepository.ResultFact(
                            resultId, command.organizationId(), command.runId(), command.nodeId(),
                            action.routeDecisionId(), action.delegationId(), action.policyDecisionId(),
                            action.approvalId(), action.action().actionId(),
                            decision.instance().agentInstanceId(), decision.registration().executorId(),
                            result.status().name(), resultSummary, clock.instant()));
        } catch (RuntimeException failure) {
            markActionInDoubt(preparation, "RESULT_FACT_WRITE_FAILED");
            return ExecutionResult.rejected("RESULT_FACT_WRITE_FAILED",
                    "adapter result evidence fact could not be persisted");
        }
        if (!recordOperationResult(command, decision, action, preparation, result, resultId,
                resultSummary)) {
            markActionInDoubt(preparation, "OPERATION_RESULT_EVIDENCE_FAILED");
            return ExecutionResult.rejected("OPERATION_RESULT_EVIDENCE_FAILED",
                    "canonical adapter result evidence could not be persisted");
        }
        if (usageFacts != null) {
            try {
                if (result.usage() != null) {
                    AgentAdapter.UsageReport usage = result.usage();
                    usageFacts.recordUsage(new UsageFactRepository.UsageFact(
                            new StableId("usage-" + resultId.value()), command.organizationId(),
                            command.runId(), action.action().actionId(), resultId,
                            decision.instance().agentInstanceId(), decision.registration().executorId(),
                            usage.inputTokens(), usage.outputTokens(), usage.cost(), usage.currency(),
                            clock.instant()));
                }
                if (result.budget() != null) {
                    AgentAdapter.BudgetReport budget = result.budget();
                    usageFacts.recordBudget(new UsageFactRepository.BudgetFact(
                            command.organizationId(), command.runId(), budget.usedActions(),
                            budget.actionLimit(), budget.currency(), clock.instant()));
                }
            } catch (RuntimeException failure) {
                markActionInDoubt(preparation, "USAGE_FACT_WRITE_FAILED");
                return ExecutionResult.rejected("USAGE_FACT_WRITE_FAILED",
                        "adapter usage or budget fact could not be persisted");
            }
        }
        RunApplicationService.NodeOutcome outcome = switch (result.status()) {
            case SUCCEEDED -> RunApplicationService.NodeOutcome.SUCCEEDED;
            case CANCELLED -> RunApplicationService.NodeOutcome.CANCELLED;
            case FAILED, REJECTED -> RunApplicationService.NodeOutcome.FAILED;
            case RUNNING -> throw new IllegalStateException("running result handled above");
        };
        List<StableId> artifactIds = new java.util.ArrayList<>();
        List<ArtifactMetadata> metadataToStore = new java.util.ArrayList<>();
        for (AgentAdapter.ArtifactRef ref : result.artifacts()) {
            StableId artifactId = new StableId("result-" + command.runId().value()
                    + "-" + ref.artifactId().value());
            ArtifactMetadata metadata;
            try {
                metadata = new ArtifactMetadata(artifactId, command.organizationId(), command.runId(),
                        decision.instance().agentInstanceId(), decision.registration().executorId(),
                        mediaType(ref.kind()), SchemaVersion.V1_0,
                        ref.locator(), ref.digest(), ref.size() >= 0 ? ref.size() : 0,
                        clock.instant(), List.of(),
                        decision.policyLease().resourceSpace().resourceSpaceId(), null);
            } catch (IllegalArgumentException invalid) {
                markActionInDoubt(preparation, "RESULT_ARTIFACT_INVALID");
                return ExecutionResult.rejected("RESULT_ARTIFACT_INVALID",
                        "adapter result contained invalid artifact metadata");
            }
            metadataToStore.add(metadata);
        }

        RunApplicationService.CommandResult recorded = runs.recordOutcome(
                new RunApplicationService.NodeOutcomeCommand(command.organizationId(),
                        command.runId(), command.nodeId(), identity(decision), outcome,
                        result.error() == null ? "ADAPTER_RESULT_" + result.status().name()
                                : result.error().code(), null, clock.instant()));
        if (recorded.outcome() == RunApplicationService.Outcome.REJECTED) {
            markActionInDoubt(preparation, "RUN_OUTCOME_WRITE_FAILED");
            return ExecutionResult.rejected(recorded.reasonCode(), recorded.message());
        }

        for (int index = 0; index < metadataToStore.size(); index++) {
            ArtifactMetadata metadata = metadataToStore.get(index);
            AgentAdapter.ArtifactRef ref = result.artifacts().get(index);
            ArtifactEvidenceApplicationService.ArtifactResult stored = artifacts.createArtifact(metadata);
            if (stored.value() == null) {
                markActionInDoubt(preparation, "ARTIFACT_WRITE_REJECTED");
                return ExecutionResult.rejected(
                        stored.error() == null ? "ARTIFACT_WRITE_REJECTED" : stored.error().code(),
                        "adapter artifact metadata was not persisted");
            }
            artifactIds.add(stored.value().metadata().artifactId());
            EvidenceStatus artifactStatus = stored.value().status();
            String artifactVerificationCode = stored.value().verificationCode();
            EvidenceRecord evidence = new EvidenceRecord(
                    new StableId("evidence-" + command.runId().value() + "-" + ref.artifactId().value()),
                    command.organizationId(), command.runId(), stored.value().metadata().artifactId(),
                    action.routeDecisionId(), action.delegationId(), action.policyDecisionId(),
                    action.approvalId(), action.action().actionId(), null, null, "ADAPTER_RESULT",
                    "adapter result persisted; status=" + result.status().name()
                            + ";verification=" + artifactVerificationCode,
                    clock.instant(), artifactStatus,
                    artifactStatus == EvidenceStatus.VERIFIED ? null : artifactVerificationCode,
                    resultId);
            ArtifactEvidenceApplicationService.EvidenceResult written = artifacts.recordEvidence(evidence);
            if (written.outcome() == ArtifactEvidenceApplicationService.Outcome.DENIED
                    || written.outcome() == ArtifactEvidenceApplicationService.Outcome.REJECTED) {
                markActionInDoubt(preparation, "EVIDENCE_WRITE_REJECTED");
                return ExecutionResult.rejected(written.error() == null ? "EVIDENCE_WRITE_REJECTED"
                                : written.error().code(),
                        "adapter result evidence references were not persisted");
            }
        }
        if (metadataToStore.isEmpty()) {
            EvidenceRecord evidence = new EvidenceRecord(
                    new StableId("evidence-" + command.runId().value() + "-"
                            + action.action().actionId().value()),
                    command.organizationId(), command.runId(), null,
                    action.routeDecisionId(), action.delegationId(), action.policyDecisionId(),
                    action.approvalId(), action.action().actionId(), null, null, "ADAPTER_RESULT",
                    resultSummary, clock.instant(), EvidenceStatus.VERIFIED, null, resultId);
            ArtifactEvidenceApplicationService.EvidenceResult written = artifacts.recordEvidence(evidence);
            if (written.outcome() == ArtifactEvidenceApplicationService.Outcome.DENIED
                    || written.outcome() == ArtifactEvidenceApplicationService.Outcome.REJECTED) {
                markActionInDoubt(preparation, "EVIDENCE_WRITE_REJECTED");
                return ExecutionResult.rejected(written.error() == null ? "EVIDENCE_WRITE_REJECTED"
                                : written.error().code(),
                        "adapter result evidence references were not persisted");
            }
        }
        if (!settleAction(preparation, result, resultId, resultSummary)) {
            return ExecutionResult.rejected("ACTION_LEDGER_WRITE_FAILED",
                    "canonical Action outcome could not be persisted");
        }
        return ExecutionResult.completed(resultId, result.status().name(), resultSummary, artifactIds);
    }

    private boolean recordOperationResult(ExecuteCommand command,
                                          ExecutorRouter.RouteDecision decision,
                                          PendingAction action,
                                          CanonicalExecutionPreparation preparation,
                                          AgentAdapter.AdapterResult result,
                                          StableId resultId,
                                          String resultSummary) {
        if (operationLedger == null || preparation.operationId() == null) return true;
        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("runId", command.runId().value());
        response.put("nodeId", command.nodeId().value());
        response.put("status", result.status().name());
        response.put("resultId", resultId.value());
        response.put("actionId", action.action().actionId().value());
        response.put("actionDigest", action.action().actionDigest());
        response.put("summary", EvidenceSanitizer.redact(resultSummary));
        if (preparation.context() != null) {
            response.put("governanceContextStatus", "VERIFIED");
            response.put("governanceContextDigest", preparation.context().digest());
        } else {
            response.put("governanceContextStatus", "EVIDENCE_GAP");
        }
        try {
            operationLedger.recordExchange(new AdapterOperationLedgerRepository.ExchangeCommand(
                    "result", "adapter-execution-result-" + command.idempotencyKey().value(),
                    decision.request().traceId(), command.organizationId(), command.runId(),
                    decision.registration().executorId(),
                    sha256(preparation.operationId() + "|result|" + resultId.value()
                            + "|" + result.status().name()), response, clock.instant()));
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private void markActionInDoubt(CanonicalExecutionPreparation preparation, String reason) {
        if (actionLedger == null || preparation == null || preparation.claim() == null
                || preparation.claim().outcome() != ActionLedgerRepository.ClaimOutcome.CLAIMED
                || preparation.claim().record() == null) return;
        var claim = preparation.claim().record();
        try {
            actionLedger.markInDoubt(new ActionLedgerRepository.InDoubtCommand(
                    claim.organizationId(), claim.runId(), claim.actionId(), claim.ownerToken(),
                    claim.version(), reason, clock.instant()));
        } catch (RuntimeException ignored) {
            // The durable ledger remains fail-closed if another owner won the
            // CAS or the database is unavailable; never retry the side effect.
        }
    }

    private boolean settleAction(CanonicalExecutionPreparation preparation,
                                 AgentAdapter.AdapterResult result,
                                 StableId resultId,
                                 String resultSummary) {
        if (actionLedger == null || preparation == null || preparation.claim() == null
                || preparation.claim().outcome() != ActionLedgerRepository.ClaimOutcome.CLAIMED
                || preparation.claim().record() == null) return true;
        var claim = preparation.claim().record();
        try {
            switch (result.status()) {
                case SUCCEEDED -> actionLedger.complete(new ActionLedgerRepository.ActionCompletion(
                        claim.organizationId(), claim.runId(), claim.actionId(), claim.ownerToken(),
                        claim.version(), resultId.value(), resultSummary, clock.instant()));
                case CANCELLED -> actionLedger.cancel(new ActionLedgerRepository.ActionCancellation(
                        claim.organizationId(), claim.runId(), claim.actionId(), claim.ownerToken(),
                        claim.version(), "ADAPTER_CANCELLED", clock.instant()));
                case FAILED, REJECTED -> actionLedger.fail(new ActionLedgerRepository.ActionFailure(
                        claim.organizationId(), claim.runId(), claim.actionId(), claim.ownerToken(),
                        claim.version(), result.error() == null
                        ? "ADAPTER_RESULT_" + result.status().name() : result.error().code(),
                        clock.instant()));
                case RUNNING -> throw new IllegalArgumentException("running result cannot settle an action");
            }
            return true;
        } catch (RuntimeException failure) {
            markActionInDoubt(preparation, "ACTION_LEDGER_WRITE_FAILED");
            return false;
        }
    }

    private static String sha256(String value) {
        try {
            return "sha256:" + java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private AdapterExecutionEvidenceRepository.RouteFact routeFact(
            ExecutorRouter.RouteDecision decision) {
        return new AdapterExecutionEvidenceRepository.RouteFact(
                decision.decisionId(), decision.request().organizationId(), decision.request().runId(),
                decision.request().nodeId(), decision.instance().agentProfileId(),
                decision.instance().agentInstanceId(), decision.registration().executorId(),
                decision.assignmentLease().leaseId(), decision.policyLease().leaseId(),
                decision.policyLease().policySet().policySetId(),
                decision.policyLease().policySet().version(),
                decision.policyLease().resourceSpace().resourceSpaceId(), decision.rulesVersion(),
                decision.request().traceId(), clock.instant());
    }

    private AdapterExecutionEvidenceRepository.ActionFact actionFact(
            ExecuteCommand command, ExecutorRouter.RouteDecision decision,
            AgentAdapter.ActionRequest action, StableId policyDecisionId, StableId approvalId) {
        return new AdapterExecutionEvidenceRepository.ActionFact(
                action.actionId(), command.organizationId(), command.runId(), command.nodeId(),
                decision.decisionId(), command.delegationId(), policyDecisionId, approvalId,
                decision.instance().agentInstanceId(), action.capabilityId().value(),
                action.operation(), action.actionDigest(), safeActionSummary(action), clock.instant());
    }

    private PendingAction recordActionFact(ExecuteCommand command,
                                           ExecutorRouter.RouteDecision decision,
                                           AgentAdapter.ActionRequest action,
                                           StableId policyDecisionId, StableId approvalId) {
        return recordActionFact(command, decision, action, policyDecisionId, approvalId,
                identityChain(decision), resourceTarget(decision, action),
                "agent-instance:" + decision.instance().agentInstanceId().value(),
                command.requiredApproverRole());
    }

    private PendingAction recordActionFact(ExecuteCommand command,
                                           ExecutorRouter.RouteDecision decision,
                                           AgentAdapter.ActionRequest action,
                                           StableId policyDecisionId, StableId approvalId,
                                           String identityChain, String resourceTarget,
                                           String requester, String requiredApproverRole) {
        try {
            artifacts.executionEvidenceRepository().recordAction(
                    actionFact(command, decision, action, policyDecisionId, approvalId));
        } catch (RuntimeException failure) {
            return null;
        }
        StableId continuationId = approvalId == null ? policyDecisionId : approvalId;
        return new PendingAction(continuationId, command, decision, action,
                command.delegationId(), decision.policyLease().policySet(),
                decision.policyLease().resourceSpace(), decision.decisionId(),
                policyDecisionId, approvalId, identityChain, resourceTarget, requester,
                requiredApproverRole);
    }

    private StableId recordReadPolicyDecision(ExecuteCommand command,
                                              ExecutorRouter.RouteDecision decision,
                                              AgentAdapter.ActionRequest action) {
        StableId policyDecisionId = new StableId("policy-" + command.runId().value()
                + "-" + action.actionId().value());
        Instant now = clock.instant();
        String identityChain = identityChain(decision);
        String resourceTarget = resourceTarget(decision, action);
        String requester = "agent-instance:" + decision.instance().agentInstanceId().value();
        PolicyDecisionRecord direct = new PolicyDecisionRecord(
                policyDecisionId, command.organizationId(), command.runId(),
                decision.instance().agentInstanceId(), command.delegationId(),
                decision.policyLease().policySet(), "adapter-read-policy",
                action.capabilityId().value(), decision.policyLease().resourceSpace(),
                action.actionDigest(), ApprovalEffect.ALLOW_ONCE, "POLICY_ALLOWED_READ_ONLY",
                "system:policy-evaluator", now, now.plus(command.approvalTtl()), now,
                identityChain, resourceTarget, requester, command.requiredApproverRole());
        ApprovalService.ServiceResult<PolicyDecisionRecord> stored =
                approvals.recordPolicyDecision(direct);
        return stored.value() == null ? null : stored.value().decisionId();
    }

    private boolean consumeDelegation(ExecuteCommand command,
                                      AgentAdapter.ActionRequest action) {
        if (delegations == null || command.delegationId() == null) return false;
        RunApplicationService.RunSnapshot snapshot = runs.snapshot(
                command.organizationId(), command.runId()).orElse(null);
        ExecutorRouter.RouteDecision decision = snapshot == null ? null
                : runs.currentRoute(command.organizationId(), command.runId(), command.nodeId()).orElse(null);
        if (decision == null) return false;
        DelegationLeaseService.ConsumptionResult result = delegations.consumeAction(
                new DelegationLeaseService.ActionContext(command.organizationId(), command.runId(),
                        command.agentInstanceId(), command.delegationId(), action.capabilityId().value(),
                        delegationScope(decision, action)));
        return result.consumed();
    }

    private ExecutionResult recordRejectedEvidence(PendingAction action, String reasonCode) {
        StableId resultId = new StableId("result-" + action.command().runId().value()
                + "-" + action.action().actionId().value());
        try {
            artifacts.executionEvidenceRepository().recordResult(
                    new AdapterExecutionEvidenceRepository.ResultFact(
                            resultId, action.command().organizationId(), action.command().runId(),
                            action.command().nodeId(), action.routeDecisionId(),
                            action.delegationId(), action.policyDecisionId(), action.approvalId(),
                            action.action().actionId(), action.command().agentInstanceId(),
                            action.decision().registration().executorId(), "REJECTED",
                            reasonCode, clock.instant()));
            ArtifactEvidenceApplicationService.EvidenceResult written = artifacts.recordEvidence(
                    new EvidenceRecord(
                            new StableId("evidence-" + action.command().runId().value()
                                    + "-" + action.action().actionId().value() + "-rejected"),
                            action.command().organizationId(), action.command().runId(), null,
                            action.routeDecisionId(), action.delegationId(),
                            action.policyDecisionId(), action.approvalId(), action.action().actionId(),
                            null, null, "ADAPTER_REJECTED", reasonCode, clock.instant(),
                            EvidenceStatus.VERIFIED, null, resultId));
            if (written.outcome() == ArtifactEvidenceApplicationService.Outcome.DENIED
                    || written.outcome() == ArtifactEvidenceApplicationService.Outcome.REJECTED) {
                return ExecutionResult.rejected(written.error() == null ? "EVIDENCE_WRITE_REJECTED"
                                : written.error().code(),
                        "rejection evidence references were not persisted");
            }
        } catch (RuntimeException failure) {
            return ExecutionResult.rejected("EVIDENCE_WRITE_REJECTED",
                    "rejection evidence references were not persisted");
        }
        return ExecutionResult.rejected(reasonCode,
                "adapter action was rejected; no result was requested");
    }

    private static DelegationResourceScope delegationScope(
            ExecutorRouter.RouteDecision decision, AgentAdapter.ActionRequest action) {
        return new DelegationResourceScope(decision.policyLease().resourceSpace(),
                Set.of(action.operation()));
    }

    private static String identityChain(ExecutorRouter.RouteDecision decision) {
        return "agent-instance:" + decision.instance().agentInstanceId().value()
                + "|profile:" + decision.instance().agentProfileId().value()
                + "|executor:" + decision.registration().executorId().value();
    }

    private static String resourceTarget(ExecutorRouter.RouteDecision decision,
                                         AgentAdapter.ActionRequest action) {
        String candidate = action.inputSummary().get("resourceTarget");
        if (candidate == null || candidate.isBlank()) candidate = action.inputSummary().get("path");
        if (candidate == null || candidate.isBlank()) {
            candidate = "resource-space:" + decision.policyLease().resourceSpace().resourceSpaceId().value();
        }
        return EvidenceSanitizer.redact(candidate.trim());
    }

    private ExecutionResult remember(ExecuteCommand command, ExecutionResult result) {
        commands.putIfAbsent(command.idempotencyKey(), new ExecutionRecord(command, result));
        return result;
    }

    private static RunApplicationService.NodeIdentity identity(ExecutorRouter.RouteDecision decision) {
        return new RunApplicationService.NodeIdentity(decision.request().organizationId(),
                decision.request().runId(), decision.request().nodeId(),
                decision.instance().agentInstanceId(), decision.assignmentLease().leaseId(),
                decision.policyLease().leaseId());
    }

    private static boolean isReadOnly(AgentAdapter.ActionRequest action) {
        return "true".equalsIgnoreCase(action.inputSummary().getOrDefault("readOnly", "false"));
    }

    private static String safeActionSummary(AgentAdapter.ActionRequest action) {
        return "operation=" + action.operation() + ";capability="
                + action.capabilityId().value() + ";digest=" + action.actionDigest();
    }

    private static String mediaType(String kind) {
        String normalized = kind == null ? "" : kind.toLowerCase(java.util.Locale.ROOT);
        if (normalized.contains("json")) return "application/json";
        if (normalized.contains("text") || normalized.contains("log")) return "text/plain";
        return "application/octet-stream";
    }

    private record CanonicalExecutionPreparation(
            boolean accepted,
            String reasonCode,
            ExecutionResult rejection,
            ActionLedgerRepository.ClaimResult claim,
            CanonicalGovernanceContext context,
            String operationId,
            ExecutionResult replayedResult) {

        private static CanonicalExecutionPreparation accepted(
                ActionLedgerRepository.ClaimResult claim,
                CanonicalGovernanceContext context,
                String operationId) {
            return new CanonicalExecutionPreparation(true, "ACCEPTED", null, claim,
                    context, operationId, null);
        }

        private static CanonicalExecutionPreparation rejected(String reasonCode, String message) {
            return new CanonicalExecutionPreparation(false, reasonCode,
                    ExecutionResult.rejected(reasonCode, message), null, null, null, null);
        }

        private static CanonicalExecutionPreparation replayed(ExecutionResult result) {
            return new CanonicalExecutionPreparation(true, "ACTION_ALREADY_SETTLED", null,
                    null, null, null, result);
        }
    }

    public record ExecuteCommand(
            StableId organizationId,
            StableId runId,
            StableId nodeId,
            StableId idempotencyKey,
            Map<String, String> inputs,
            AgentAdapter.Budget budget,
            java.util.Set<String> permissions,
            Duration approvalTtl,
            Instant requestedAt,
            StableId agentInstanceId,
            StableId delegationId,
            String requiredApproverRole
    ) {
        public ExecuteCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            idempotencyKey = Objects.requireNonNull(idempotencyKey);
            inputs = inputs == null ? Map.of() : Map.copyOf(inputs);
            budget = Objects.requireNonNull(budget);
            permissions = permissions == null ? java.util.Set.of() : Set.copyOf(permissions);
            approvalTtl = approvalTtl == null ? Duration.ofMinutes(5) : approvalTtl;
            requestedAt = Objects.requireNonNull(requestedAt);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            requiredApproverRole = requiredApproverRole == null || requiredApproverRole.isBlank()
                    ? ApprovalService.LOCAL_OWNER : requiredApproverRole.trim();
        }

        /** Compatibility constructor for callers that have not yet supplied a delegation. */
        public ExecuteCommand(StableId organizationId, StableId runId, StableId nodeId,
                              StableId idempotencyKey, Map<String, String> inputs,
                              AgentAdapter.Budget budget, java.util.Set<String> permissions,
                              Duration approvalTtl, Instant requestedAt,
                              StableId agentInstanceId) {
            this(organizationId, runId, nodeId, idempotencyKey, inputs, budget, permissions,
                    approvalTtl, requestedAt, agentInstanceId, null, ApprovalService.LOCAL_OWNER);
        }
    }

    public record ApprovalCommand(StableId decisionId, StableId organizationId,
                                  StableId runId, StableId agentInstanceId,
                                  String actionDigest) {
        public ApprovalCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionDigest = Objects.requireNonNull(actionDigest);
        }
    }

    public record ExecutionResult(String status, String code, String message,
                                  StableId decisionId, String adapterStatus,
                                  String summary, List<StableId> artifactIds,
                                  boolean idempotent, StableId resultId) {
        public ExecutionResult {
            status = Objects.requireNonNull(status);
            code = Objects.requireNonNull(code);
            message = message == null ? "" : message;
            artifactIds = List.copyOf(artifactIds == null ? List.of() : artifactIds);
        }

        static ExecutionResult waiting(StableId decisionId, String code) {
            return new ExecutionResult("WAITING_APPROVAL", code,
                    "waiting for a scoped ALLOW_ONCE decision", decisionId,
                    null, "", List.of(), false, null);
        }

        static ExecutionResult started(String code) {
            return new ExecutionResult("STARTED", code, "adapter result is not terminal",
                    null, "RUNNING", "", List.of(), false, null);
        }

        static ExecutionResult completed(StableId resultId, String status, String summary,
                                         List<StableId> artifacts) {
            return new ExecutionResult("COMPLETED", "RESULT_WRITTEN", "adapter result written",
                    null, status, summary, artifacts, false, resultId);
        }

        static ExecutionResult rejected(String code, String message) {
            return new ExecutionResult("REJECTED", code, message, null,
                    "REJECTED", "", List.of(), false, null);
        }

        ExecutionResult asIdempotent() {
            return new ExecutionResult(status, code, message, decisionId, adapterStatus,
                    summary, artifactIds, true, resultId);
        }
    }

    private record ExecutionRecord(ExecuteCommand command, ExecutionResult result) {}

    private record PendingAction(StableId decisionId, ExecuteCommand command,
                                 ExecutorRouter.RouteDecision decision,
                                 AgentAdapter.ActionRequest action,
                                 StableId delegationId, PolicySetRef policySet,
                                 ResourceSpaceRef resourceSpace, StableId routeDecisionId,
                                 StableId policyDecisionId, StableId approvalId,
                                 String identityChain, String resourceTarget,
                                 String requester, String requiredApproverRole) {}
}
