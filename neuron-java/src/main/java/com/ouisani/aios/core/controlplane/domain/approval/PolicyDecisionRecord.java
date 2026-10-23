package com.ouisani.aios.core.controlplane.domain.approval;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;

import java.time.Instant;
import java.util.Objects;

/** Fixed, traceable policy decision joined to one identity, target and digest. */
public record PolicyDecisionRecord(
        StableId decisionId,
        StableId organizationId,
        StableId runId,
        StableId agentInstanceId,
        StableId delegationId,
        PolicySetRef policySet,
        String ruleId,
        String capability,
        ResourceSpaceRef resourceSpace,
        String actionDigest,
        ApprovalEffect effect,
        String reason,
        String humanPrincipal,
        Instant createdAt,
        Instant expiresAt,
        Instant decidedAt,
        String identityChain,
        String resourceTarget,
        String requester,
        String requiredApproverRole
) {
    public PolicyDecisionRecord {
        decisionId = Objects.requireNonNull(decisionId, "decision id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "agent instance id must not be null");
        delegationId = Objects.requireNonNull(delegationId, "delegation id must not be null");
        policySet = Objects.requireNonNull(policySet, "policy set must not be null");
        ruleId = requireText(ruleId, "rule id");
        capability = requireText(capability, "capability");
        resourceSpace = Objects.requireNonNull(resourceSpace, "resource space must not be null");
        actionDigest = requireText(actionDigest, "action digest");
        effect = Objects.requireNonNull(effect, "decision effect must not be null");
        reason = requireText(reason, "decision reason");
        humanPrincipal = requireText(humanPrincipal, "human principal");
        createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (!expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("decision expiry must be after creation");
        }
        if (decidedAt != null && decidedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("decision timestamp cannot precede creation");
        }
        identityChain = requireText(identityChain, "identity chain", 4096);
        resourceTarget = requireText(resourceTarget, "resource target", 2048);
        requester = requireText(requester, "requester", 512);
        requiredApproverRole = requireText(requiredApproverRole, "required approver role", 256);
    }

    /** Compatibility constructor for pre-Approval-Center callers. */
    public PolicyDecisionRecord(StableId decisionId, StableId organizationId, StableId runId,
                                StableId agentInstanceId, StableId delegationId,
                                PolicySetRef policySet, String ruleId, String capability,
                                ResourceSpaceRef resourceSpace, String actionDigest,
                                ApprovalEffect effect, String reason, String humanPrincipal,
                                Instant createdAt, Instant expiresAt, Instant decidedAt) {
        this(decisionId, organizationId, runId, agentInstanceId, delegationId, policySet, ruleId,
                capability, resourceSpace, actionDigest, effect, reason, humanPrincipal,
                createdAt, expiresAt, decidedAt,
                "legacy", "legacy.unknown", "legacy.unknown", "local-owner");
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > 512) {
            throw new IllegalArgumentException(field + " is invalid");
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
