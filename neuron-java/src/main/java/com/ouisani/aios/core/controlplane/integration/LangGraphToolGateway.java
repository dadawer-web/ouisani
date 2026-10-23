package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Host-side gateway for the optional LangGraph tool node.
 *
 * <p>LangGraph is an orchestration framework, not an authorization source.
 * The node may submit a structured action only to this explicitly injected
 * gateway.  The gateway validates the canonical identity/evidence facts,
 * delegates authorization and the durable claim to {@link GovernedToolExecutor},
 * and writes the result fact before returning.  No framework callback, tool
 * registry, or caller-provided "allowed" flag can bypass this boundary.</p>
 *
 * <p>The tool and evidence context are supplied by the host composition.  A
 * missing or inconsistent context is a fail-closed rejection; this class does
 * not invent Organization, Run, Delegation, Policy, Approval or Evidence IDs.</p>
 */
public final class LangGraphToolGateway {

    private final GovernedToolExecutor governedTools;
    private final AdapterExecutionEvidenceRepository evidence;
    private final Clock clock;

    public LangGraphToolGateway(ActionGate actionGate,
                                DelegationLeaseService delegations,
                                ActionLedgerRepository actionLedger,
                                AdapterExecutionEvidenceRepository evidence,
                                Clock clock) {
        this.governedTools = new GovernedToolExecutor(
                Objects.requireNonNull(actionGate, "action gate must not be null"),
                Objects.requireNonNull(delegations, "delegation service must not be null"),
                Objects.requireNonNull(actionLedger, "action ledger must not be null"));
        this.evidence = Objects.requireNonNull(evidence, "evidence repository must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Requests one fixed Tool invocation from a LangGraph node.
     *
     * <p>The generic type is intentionally tied to the request.  There is no
     * lookup by tool name and no fallback to a global registry.</p>
     */
    public <I extends ToolInput> Result request(Request<I> request) {
        Objects.requireNonNull(request, "LangGraph tool request must not be null");
        String structuralFailure = validate(request);
        if (structuralFailure != null) return Result.rejected(structuralFailure);

        try {
            evidence.recordRoute(request.evidence().route());
            evidence.recordAction(request.evidence().action());
        } catch (RuntimeException failure) {
            return Result.rejected("EVIDENCE_PRECONDITION_FAILED");
        }

        GovernedToolExecutor.ExecutionResult execution;
        try {
            execution = governedTools.execute(request.envelope(), request.tool(), request.input(),
                    request.context(), request.checker(), request.delegationContext());
        } catch (RuntimeException failure) {
            // The fixed tool was never allowed to leak a raw exception to the
            // framework or to persist exception text as evidence.
            return recordResult(request, false, false, "GOVERNED_EXECUTION_FAILED");
        }

        String reason = execution.success()
                ? "LANGGRAPH_TOOL_COMPLETED"
                : safeReason(execution.errorCode());
        boolean success = execution.success();
        Result persisted = recordResult(request, success, execution.duplicate(), reason);
        if (!persisted.success() && success) return persisted;
        return persisted;
    }

    /** Scope-checked reverse lookup used by replay/audit consumers. */
    public Optional<AdapterExecutionEvidenceRepository.ExecutionEvidence> findEvidence(
            EvidenceContext context) {
        Objects.requireNonNull(context, "evidence context must not be null");
        return evidence.findExecutionEvidenceByAction(context.action().organizationId(),
                context.action().runId(), context.action().actionId());
    }

    private Result recordResult(Request<?> request, boolean success, boolean duplicate,
                                String reason) {
        String status = success ? "SUCCEEDED" : "REJECTED";
        try {
            evidence.recordResult(new AdapterExecutionEvidenceRepository.ResultFact(
                    request.evidence().resultId(), request.evidence().action().organizationId(),
                    request.evidence().action().runId(), request.evidence().action().nodeId(),
                    request.evidence().route().routeDecisionId(),
                    request.evidence().action().delegationId(),
                    request.evidence().action().policyDecisionId(),
                    request.evidence().action().approvalId(),
                    request.evidence().action().actionId(),
                    request.evidence().action().agentInstanceId(),
                    request.evidence().route().executorId(), status, reason, clock.instant()));
        } catch (RuntimeException failure) {
            return Result.rejected("EVIDENCE_RESULT_WRITE_FAILED");
        }
        Optional<AdapterExecutionEvidenceRepository.ExecutionEvidence> reverse = findEvidence(
                request.evidence());
        if (reverse.isEmpty()) return Result.rejected("EVIDENCE_GAP");
        return new Result(success, false, duplicate, reason, reverse.get());
    }

    private static String validate(Request<?> request) {
        ActionEnvelope envelope = request.envelope();
        Tool<?> tool = request.tool();
        EvidenceContext facts = request.evidence();
        if (envelope == null || tool == null || request.input() == null
                || request.context() == null || request.checker() == null
                || request.delegationContext() == null || facts == null) {
            return "CANONICAL_CONTEXT_REQUIRED";
        }
        if (envelope.tenantId() == null || envelope.runId() == null
                || envelope.nodeId() == null || envelope.agentId() == null
                || envelope.executorId() == null || envelope.delegationId() == null
                || envelope.policyDecisionId() == null || envelope.actionId() == null
                || envelope.idempotencyKey() == null) {
            return "CANONICAL_CONTEXT_INCOMPLETE";
        }
        if (!envelope.toolName().equals(tool.name())) return "TOOL_BINDING_MISMATCH";
        if (!envelope.agentId().equals(request.context().agentId())) {
            return "CANONICAL_IDENTITY_MISMATCH";
        }
        if (!envelope.delegationId().equals(request.delegationContext().delegationId().value())) {
            return "DELEGATION_CONTEXT_MISMATCH";
        }
        if (!facts.matches(envelope, tool.name())) return "EVIDENCE_CONTEXT_MISMATCH";
        return null;
    }

    private static String safeReason(String errorCode) {
        if (errorCode == null || !errorCode.matches("[A-Za-z0-9_:-]{1,96}")) {
            return "GOVERNED_ACTION_REJECTED";
        }
        return errorCode.toUpperCase(java.util.Locale.ROOT);
    }

    public record Request<I extends ToolInput>(
            ActionEnvelope envelope,
            Tool<I> tool,
            I input,
            ToolContext context,
            PermissionChecker checker,
            DelegationLeaseService.ActionContext delegationContext,
            EvidenceContext evidence) {
    }

    /** Complete route/action/result facts supplied by the canonical host. */
    public record EvidenceContext(
            AdapterExecutionEvidenceRepository.RouteFact route,
            AdapterExecutionEvidenceRepository.ActionFact action,
            com.ouisani.aios.core.controlplane.domain.common.StableId resultId) {
        public EvidenceContext {
            route = Objects.requireNonNull(route, "route evidence must not be null");
            action = Objects.requireNonNull(action, "action evidence must not be null");
            resultId = Objects.requireNonNull(resultId, "result evidence must not be null");
        }

        private boolean matches(ActionEnvelope envelope, String toolName) {
            return route.organizationId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.tenantId()))
                    && route.runId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.runId()))
                    && route.nodeId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.nodeId()))
                    && route.agentInstanceId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.agentId()))
                    && route.executorId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.executorId()))
                    && action.organizationId().equals(route.organizationId())
                    && action.runId().equals(route.runId())
                    && action.nodeId().equals(route.nodeId())
                    && action.actionId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.actionId()))
                    && action.agentInstanceId().equals(route.agentInstanceId())
                    && action.delegationId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.delegationId()))
                    && action.policyDecisionId().equals(new com.ouisani.aios.core.controlplane.domain.common.StableId(envelope.policyDecisionId()))
                    && Objects.equals(action.approvalId(), optionalId(envelope.approvalId()))
                    && action.operation().equals(envelope.actionType())
                    && action.actionDigest().equals(envelope.actionDigest())
                    && action.capability().equals(toolName);
        }

        private static com.ouisani.aios.core.controlplane.domain.common.StableId optionalId(String value) {
            return value == null || value.isBlank() ? null
                    : new com.ouisani.aios.core.controlplane.domain.common.StableId(value);
        }
    }

    public record Result(boolean success, boolean evidenceGap, boolean duplicate,
                         String reasonCode,
                         AdapterExecutionEvidenceRepository.ExecutionEvidence evidence) {
        private static Result rejected(String reason) {
            return new Result(false, reason != null && reason.startsWith("EVIDENCE_"),
                    false, reason, null);
        }
    }
}
