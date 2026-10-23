package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Comparator;
import java.util.List;

/**
 * Pure policy decision function.  It never invokes a Tool, Approval service,
 * budget consumer, clock or persistence boundary.
 */
public final class PolicyDecisionEngine {

    private static final Comparator<PolicyRule> PRECEDENCE =
            Comparator.comparingInt(PolicyRule::priority)
                    .thenComparing(rule -> rule.ruleId().value());

    private PolicyDecisionEngine() {
    }

    public static PolicyEvaluation evaluate(PolicyVersion version, PolicyAction action) {
        List<PolicyRule> matched = version.rules().stream()
                .filter(rule -> rule.matches(action))
                .sorted(PRECEDENCE)
                .toList();
        List<StableId> matchedIds = matched.stream().map(PolicyRule::ruleId).toList();
        if (matched.isEmpty()) {
            return new PolicyEvaluation(PolicyEvaluationOutcome.DENY, List.of(),
                    null, null, null, "DEFAULT_DENY");
        }

        // Deny overrides every less restrictive result, independent of map or
        // insertion order.  Approval is stricter than an ordinary allow.
        PolicyRule governing = matched.stream()
                .filter(rule -> rule.effect() == PolicyEffect.DENY)
                .min(PRECEDENCE)
                .orElseGet(() -> matched.stream()
                        .filter(rule -> rule.effect() == PolicyEffect.REQUIRE_APPROVAL)
                        .min(PRECEDENCE)
                        .orElse(matched.getFirst()));
        PolicyEvaluationOutcome outcome = governing.effect() == PolicyEffect.DENY
                ? PolicyEvaluationOutcome.DENY
                : governing.effect() == PolicyEffect.REQUIRE_APPROVAL
                ? PolicyEvaluationOutcome.REQUIRE_APPROVAL
                : PolicyEvaluationOutcome.ALLOW;
        String route = outcome == PolicyEvaluationOutcome.REQUIRE_APPROVAL
                ? governing.approvalRoute() : null;
        return new PolicyEvaluation(outcome, matchedIds, governing.ruleId(), route,
                outcome == PolicyEvaluationOutcome.DENY ? null : governing.ttl(), outcome == PolicyEvaluationOutcome.DENY
                ? "DENY_OVERRIDES" : outcome == PolicyEvaluationOutcome.REQUIRE_APPROVAL
                ? "APPROVAL_REQUIRED" : "EXPLICIT_ALLOW");
    }
}
