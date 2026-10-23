package com.ouisani.aios.core.controlplane.domain.approval;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;

import java.time.Instant;
import java.util.Objects;

/** Immutable, run-scoped approval request.  Parameter text is a bounded summary, not raw input. */
public record ApprovalRequest(
        StableId decisionId,
        StableId organizationId,
        StableId runId,
        StableId agentInstanceId,
        StableId actionId,
        String actionDigest,
        String parameterSummary,
        RiskLevel risk,
        Instant createdAt,
        Instant expiresAt,
        ApprovalStatus status,
        String identityChain,
        String capability,
        String resourceTarget,
        PolicySetRef policyVersion,
        String ruleId,
        String requester,
        String requiredApproverRole,
        Instant revokedAt,
        String revokedBy,
        String revocationReason
) {
    public ApprovalRequest {
        decisionId = Objects.requireNonNull(decisionId, "decision id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "agent instance id must not be null");
        actionId = Objects.requireNonNull(actionId, "action id must not be null");
        actionDigest = requireDigest(actionDigest);
        parameterSummary = requireSummary(parameterSummary);
        risk = Objects.requireNonNull(risk, "risk must not be null");
        createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (!expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("approval expiry must be after creation");
        }
        status = Objects.requireNonNull(status, "approval status must not be null");
        identityChain = requireText(identityChain, "identity chain", 4096);
        capability = requireText(capability, "capability", 512);
        resourceTarget = requireText(resourceTarget, "resource target", 2048);
        ruleId = ruleId == null ? null : requireText(ruleId, "rule id", 512);
        requester = requireText(requester, "requester", 512);
        requiredApproverRole = requireText(requiredApproverRole, "required approver role", 256);
        if (revokedAt != null && revokedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("revocation timestamp cannot precede creation");
        }
        if ((revokedBy == null) != (revocationReason == null)) {
            throw new IllegalArgumentException("revocation metadata must be complete");
        }
        if (revokedBy != null) revokedBy = requireText(revokedBy, "revoked by", 512);
        if (revocationReason != null) {
            revocationReason = requireText(revocationReason, "revocation reason", 512);
        }
    }

    /** Compatibility constructor for pre-Approval-Center callers. */
    public ApprovalRequest(StableId decisionId, StableId organizationId, StableId runId,
                           StableId agentInstanceId, StableId actionId, String actionDigest,
                           String parameterSummary, RiskLevel risk, Instant createdAt,
                           Instant expiresAt, ApprovalStatus status) {
        this(decisionId, organizationId, runId, agentInstanceId, actionId, actionDigest,
                parameterSummary, risk, createdAt, expiresAt, status,
                "legacy", "legacy.unknown", "legacy.unknown", null, null,
                "legacy.unknown", "local-owner",
                null, null, null);
    }

    /** Public contract uses approvalId; storage remains decision_id for compatibility. */
    public StableId approvalId() {
        return decisionId;
    }

    private static String requireDigest(String value) {
        Objects.requireNonNull(value, "action digest must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > 256) {
            throw new IllegalArgumentException("action digest is invalid");
        }
        return value;
    }

    private static String requireSummary(String value) {
        Objects.requireNonNull(value, "parameter summary must not be null");
        if (value.length() > 2048 || !value.equals(value.trim())) {
            throw new IllegalArgumentException("parameter summary is invalid");
        }
        return value;
    }

    private static String requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }
}
