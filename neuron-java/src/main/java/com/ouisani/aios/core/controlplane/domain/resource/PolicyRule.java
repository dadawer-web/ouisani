package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/** Immutable rule used by the pure policy simulator. */
public record PolicyRule(
        StableId ruleId,
        String subject,
        StableId capabilityId,
        String resourceSelector,
        String condition,
        PolicyEffect effect,
        PolicyRisk risk,
        String approvalRoute,
        Duration ttl,
        int priority
) {

    public PolicyRule {
        ruleId = Objects.requireNonNull(ruleId, "policy rule id must not be null");
        subject = requiredText(subject, "policy rule subject", 256);
        capabilityId = Objects.requireNonNull(capabilityId,
                "policy rule capability must not be null");
        resourceSelector = requiredText(resourceSelector, "policy resource selector", 1024);
        condition = requiredText(condition, "policy rule condition", 1024);
        effect = Objects.requireNonNull(effect, "policy rule effect must not be null");
        risk = Objects.requireNonNull(risk, "policy rule risk must not be null");
        approvalRoute = approvalRoute == null || approvalRoute.isBlank()
                ? null : requiredText(approvalRoute, "policy approval route", 256);
        ttl = Objects.requireNonNull(ttl, "policy rule TTL must not be null");
        if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("policy rule TTL must be positive and at most 30 days");
        }
        if (effect == PolicyEffect.REQUIRE_APPROVAL && approvalRoute == null) {
            throw new IllegalArgumentException("approval rule needs an approval route");
        }
        if (priority < 0) throw new IllegalArgumentException("policy rule priority must not be negative");
    }

    public boolean matches(PolicyAction action) {
        Objects.requireNonNull(action, "policy action must not be null");
        return matchesSubject(action.subject())
                && capabilityId.equals(action.capabilityId())
                && matchesSelector(resourceSelector, action.resource())
                && matchesCondition(condition, action.attributes());
    }

    public boolean grantsAccess() {
        return effect != PolicyEffect.DENY;
    }

    public boolean isHighRisk() {
        return risk.atLeast(PolicyRisk.HIGH);
    }

    private boolean matchesSubject(String value) {
        return "*".equals(subject) || subject.equals(value);
    }

    private static boolean matchesSelector(String selector, String value) {
        if ("*".equals(selector)) return true;
        if (selector.endsWith("*")) return value.startsWith(selector.substring(0, selector.length() - 1));
        return selector.equals(value);
    }

    /** Minimal deterministic condition language: always or key=value&&key2=value2. */
    private static boolean matchesCondition(String expression, Map<String, String> attributes) {
        if ("always".equalsIgnoreCase(expression)) return true;
        for (String term : expression.split("&&", -1)) {
            String[] pair = term.split("=", 2);
            if (pair.length != 2 || pair[0].isBlank()
                    || !pair[0].equals(pair[0].trim())
                    || !pair[1].equals(attributes.get(pair[0]))) {
                return false;
            }
        }
        return true;
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
