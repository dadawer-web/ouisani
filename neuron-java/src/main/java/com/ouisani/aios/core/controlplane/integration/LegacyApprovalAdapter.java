package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;
import java.util.Optional;

/**
 * Compatibility boundary between the legacy EventBus approval channel and the
 * persistent Local Alpha approval service.
 *
 * <p>This adapter deliberately accepts the already validated, typed command
 * objects rather than inventing control-plane identifiers from display text.
 * A legacy payload that cannot supply the complete binding is rejected by the
 * transport caller and never becomes an approval record.</p>
 */
public final class LegacyApprovalAdapter {

    private final ApprovalService approvals;

    public LegacyApprovalAdapter(ApprovalService approvals) {
        this.approvals = Objects.requireNonNull(approvals, "approval service must not be null");
    }

    /** Persist an EventBus request idempotently before it is shown to a client. */
    public RequestResult persist(ApprovalService.RequestCommand command) {
        if (command == null) return RequestResult.rejected("APPROVAL_CONTEXT_MISSING");
        try {
            ApprovalService.ServiceResult<ApprovalRequest> result = approvals.request(command);
            return switch (result.outcome()) {
                case CREATED -> RequestResult.accepted("APPROVAL_CREATED");
                case IDEMPOTENT -> RequestResult.accepted("APPROVAL_IDEMPOTENT");
                case REJECTED -> RequestResult.rejected(
                        result.reasonCode() == null ? "APPROVAL_PERSISTENCE_REJECTED" : result.reasonCode());
                case ALLOWED_ONCE, DENIED, REVOKED ->
                        RequestResult.rejected("APPROVAL_STATE_CONFLICT");
            };
        } catch (RuntimeException failure) {
            return RequestResult.rejected("APPROVAL_PERSISTENCE_FAILED");
        }
    }

    /**
     * Apply one UI decision, then atomically consume ALLOW_ONCE.  The legacy
     * ALWAYS_TARGET value is intentionally converted to a persistent DENY:
     * the Local Alpha contract has no permanent allow effect.
     */
    public DecisionResult decide(StableId decisionId, String actionDigest, String response,
                                 String reason, boolean approvalConsumerPresent) {
        if (decisionId == null || actionDigest == null || actionDigest.isBlank()) {
            return DecisionResult.rejected("APPROVAL_CONTEXT_MISSING");
        }
        Optional<ApprovalRequest> request = approvals.findRequest(decisionId);
        if (request.isEmpty()) return DecisionResult.rejected("APPROVAL_NOT_FOUND");

        ApprovalRequest current = request.get();
        String safeResponse = "ALWAYS_TARGET".equalsIgnoreCase(Objects.requireNonNullElse(response, ""))
                ? "DENY" : response;
        String safeReason = "ALWAYS_TARGET".equalsIgnoreCase(Objects.requireNonNullElse(response, ""))
                ? "PERMANENT_APPROVAL_NOT_SUPPORTED" : reason;
        ApprovalService.ServiceResult<ApprovalRequest> result = approvals.decide(
                new ApprovalService.DecisionCommand(decisionId, current.organizationId(),
                        current.runId(), current.agentInstanceId(), actionDigest, safeResponse,
                        safeReason, approvalConsumerPresent));
        if (result.outcome() != ApprovalService.Outcome.ALLOWED_ONCE) {
            return DecisionResult.denied(result.reasonCode() == null
                    ? "APPROVAL_DENIED" : result.reasonCode());
        }

        Optional<PolicyDecisionRecord> policy = approvals.findDecision(decisionId);
        if (policy.isEmpty()) return DecisionResult.rejected("POLICY_DECISION_NOT_FOUND");
        PolicyDecisionRecord binding = policy.get();
        var consumed = approvals.consume(new ApprovalService.ConsumeCommand(
                decisionId, current.organizationId(), current.runId(), current.agentInstanceId(),
                current.actionId(), actionDigest, binding.delegationId(), binding.policySet(),
                binding.capability(), binding.resourceSpace(), approvalConsumerPresent));
        return consumed.outcome() == com.ouisani.aios.core.controlplane.application.PolicyDecisionRepository.ConsumeOutcome.ALLOWED
                ? DecisionResult.allowed("ALLOWED_ONCE_CONSUMED")
                : DecisionResult.denied(consumed.reasonCode());
    }

    public record RequestResult(boolean accepted, String reasonCode) {
        public RequestResult {
            reasonCode = requireCode(reasonCode);
        }

        static RequestResult accepted(String code) {
            return new RequestResult(true, code);
        }

        static RequestResult rejected(String code) {
            return new RequestResult(false, code);
        }
    }

    public record DecisionResult(boolean allowed, boolean rejected, String reasonCode) {
        public DecisionResult {
            reasonCode = requireCode(reasonCode);
        }

        static DecisionResult allowed(String code) {
            return new DecisionResult(true, false, code);
        }

        static DecisionResult denied(String code) {
            return new DecisionResult(false, false, requireCode(code));
        }

        static DecisionResult rejected(String code) {
            return new DecisionResult(false, true, code);
        }
    }

    private static String requireCode(String code) {
        if (code == null || code.isBlank()) return "APPROVAL_ADAPTER_ERROR";
        return code;
    }
}
