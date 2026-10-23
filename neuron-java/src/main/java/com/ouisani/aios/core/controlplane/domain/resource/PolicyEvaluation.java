package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Structured, side-effect-free policy evaluation result. */
public record PolicyEvaluation(
        PolicyEvaluationOutcome outcome,
        List<StableId> matchedRuleIds,
        StableId governingRuleId,
        String approvalRoute,
        Duration ttl,
        String reason
) {

    public PolicyEvaluation {
        outcome = Objects.requireNonNull(outcome, "policy evaluation outcome must not be null");
        matchedRuleIds = matchedRuleIds == null ? List.of() : List.copyOf(matchedRuleIds);
        reason = Objects.requireNonNull(reason, "policy evaluation reason must not be null");
        if (reason.isBlank() || !reason.equals(reason.trim())) {
            throw new IllegalArgumentException("policy evaluation reason is invalid");
        }
        if (outcome == PolicyEvaluationOutcome.REQUIRE_APPROVAL
                && (approvalRoute == null || approvalRoute.isBlank())) {
            throw new IllegalArgumentException("approval evaluation needs a route");
        }
        if (outcome != PolicyEvaluationOutcome.REQUIRE_APPROVAL && approvalRoute != null) {
            throw new IllegalArgumentException("only approval evaluation may have a route");
        }
        if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
            throw new IllegalArgumentException("policy evaluation TTL must be positive");
        }
    }

    public boolean requiresApproval() {
        return outcome == PolicyEvaluationOutcome.REQUIRE_APPROVAL;
    }
}
