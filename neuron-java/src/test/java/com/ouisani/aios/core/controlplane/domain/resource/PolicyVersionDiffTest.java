package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyVersionDiffTest {

    private static final StableId ORG = new StableId("org-policy-diff");
    private static final StableId POLICY = new StableId("policy-diff");
    private static final Instant NOW = Instant.parse("2026-02-05T00:00:00Z");

    @Test
    void requiringApprovalIsNotAnAccessExpansion() {
        PolicyVersion allow = version(rule("rule", "agent:a", "space/a", PolicyEffect.ALLOW,
                PolicyRisk.LOW));
        PolicyVersion approval = version(rule("rule", "agent:a", "space/a",
                PolicyEffect.REQUIRE_APPROVAL, PolicyRisk.HIGH));

        PolicyVersionDiff diff = PolicyVersionDiff.compare(allow, approval);

        assertTrue(diff.modifiedRuleIds().contains(new StableId("rule")));
        assertFalse(diff.scopeExpansionRuleIds().contains(new StableId("rule")));
        assertFalse(diff.highRiskExpansion());
        assertFalse(diff.requiresExplicitConfirmation());
    }

    @Test
    void approvalToAllowAndExactSubjectToGlobalAreExpansions() {
        PolicyVersion before = version(rule("approval", "agent:a", "space/a",
                PolicyEffect.REQUIRE_APPROVAL, PolicyRisk.HIGH));
        PolicyVersion after = version(
                rule("approval", "*", "space/*", PolicyEffect.ALLOW, PolicyRisk.HIGH));

        PolicyVersionDiff diff = PolicyVersionDiff.compare(before, after);

        assertTrue(diff.scopeExpansionRuleIds().contains(new StableId("approval")));
        assertTrue(diff.highRiskExpansion());
        assertTrue(diff.requiresExplicitConfirmation());
    }

    @Test
    void deterministicListsAreSortedByStableRuleId() {
        PolicyVersion before = version();
        PolicyVersion after = version(
                rule("z-rule", "agent:a", "space/z", PolicyEffect.ALLOW, PolicyRisk.LOW),
                rule("a-rule", "agent:a", "space/a", PolicyEffect.DENY, PolicyRisk.LOW));

        PolicyVersionDiff diff = PolicyVersionDiff.compare(before, after);

        assertTrue(diff.addedRuleIds().equals(List.of(new StableId("a-rule"),
                new StableId("z-rule"))));
    }

    @Test
    void conditionAndPriorityChangesAreConservativePotentialExpansions() {
        PolicyRule beforeRule = new PolicyRule(new StableId("rule"), "agent:a",
                new StableId("cap-write"), "space/a", "mode=readonly", PolicyEffect.ALLOW,
                PolicyRisk.HIGH, null, Duration.ofMinutes(5), 10);
        PolicyRule afterRule = new PolicyRule(new StableId("rule"), "agent:a",
                new StableId("cap-write"), "space/a", "mode=write", PolicyEffect.ALLOW,
                PolicyRisk.LOW, null, Duration.ofMinutes(5), 0);

        PolicyVersionDiff diff = PolicyVersionDiff.compare(version(beforeRule), version(afterRule));

        assertTrue(diff.scopeExpansionRuleIds().contains(new StableId("rule")));
        assertTrue(diff.highRiskExpansion(), "the previous high-risk rule still needs confirmation");
        assertTrue(diff.requiresExplicitConfirmation());
    }

    @Test
    void sourceVersionMustStayWithinTheSamePolicySet() {
        assertThrows(IllegalArgumentException.class, () -> new PolicyVersion(
                new PolicySetRef(POLICY, 2), ORG, PolicyVersionStatus.DRAFT, NOW, "test",
                new PolicySetRef(new StableId("other-policy"), 1), List.of(), "", "org", 0));
        assertThrows(IllegalArgumentException.class, () -> new PolicyVersionBinding(
                new StableId("binding"), ORG, new PolicySetRef(POLICY, 2), "*", "*", NOW,
                "test", new PolicySetRef(new StableId("other-policy"), 1),
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"));
    }

    private static PolicyVersion version(PolicyRule... rules) {
        return new PolicyVersion(new PolicySetRef(POLICY, 1), ORG,
                PolicyVersionStatus.DRAFT, NOW, "test", null, List.of(rules), "", "org", 0);
    }

    private static PolicyRule rule(String id, String subject, String resource,
                                   PolicyEffect effect, PolicyRisk risk) {
        return new PolicyRule(new StableId(id), subject, new StableId("cap-write"), resource,
                "always", effect, risk,
                effect == PolicyEffect.REQUIRE_APPROVAL ? "human-review" : null,
                Duration.ofMinutes(5), 0);
    }
}
