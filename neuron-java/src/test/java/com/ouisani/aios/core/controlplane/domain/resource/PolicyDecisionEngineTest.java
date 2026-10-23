package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PolicyDecisionEngineTest {

    private static final StableId ORG = new StableId("org-policy-engine");
    private static final StableId POLICY = new StableId("policy-engine");
    private static final StableId CAP = new StableId("cap-read");
    private static final Instant NOW = Instant.parse("2026-02-05T00:00:00Z");

    @Test
    void defaultDenyHasNoFabricatedGoverningRule() {
        PolicyEvaluation result = PolicyDecisionEngine.evaluate(version(List.of()), action("read"));
        assertEquals(PolicyEvaluationOutcome.DENY, result.outcome());
        assertEquals("DEFAULT_DENY", result.reason());
        assertNull(result.governingRuleId());
        assertEquals(List.of(), result.matchedRuleIds());
    }

    @Test
    void explicitAllowAndApprovalAreStructured() {
        PolicyRule allow = rule("allow-read", "agent:a", "read", "space/a", PolicyEffect.ALLOW,
                PolicyRisk.LOW, null, 20);
        PolicyRule approval = rule("approve-write", "agent:a", "write", "space/a",
                PolicyEffect.REQUIRE_APPROVAL, PolicyRisk.HIGH, "human-review", 10);
        assertEquals(PolicyEvaluationOutcome.ALLOW,
                PolicyDecisionEngine.evaluate(version(List.of(allow)), action("read")).outcome());
        PolicyEvaluation approvalResult = PolicyDecisionEngine.evaluate(
                version(List.of(approval)), action("write"));
        assertEquals(PolicyEvaluationOutcome.REQUIRE_APPROVAL, approvalResult.outcome());
        assertEquals("human-review", approvalResult.approvalRoute());
        assertEquals(new StableId("approve-write"), approvalResult.governingRuleId());
    }

    @Test
    void denyOverridesAllowRegardlessOfPriorityOrListOrder() {
        PolicyRule allow = rule("allow", "agent:a", "read", "space/*", PolicyEffect.ALLOW,
                PolicyRisk.LOW, null, 0);
        PolicyRule deny = rule("deny", "agent:a", "read", "space/a", PolicyEffect.DENY,
                PolicyRisk.HIGH, null, 99);
        PolicyEvaluation result = PolicyDecisionEngine.evaluate(version(List.of(allow, deny)), action("read"));
        assertEquals(PolicyEvaluationOutcome.DENY, result.outcome());
        assertEquals(new StableId("deny"), result.governingRuleId());
        assertEquals(List.of(new StableId("allow"), new StableId("deny")), result.matchedRuleIds());
        assertEquals("DENY_OVERRIDES", result.reason());
    }

    @Test
    void conditionAndSelectorAreDeterministicAndRuleShapeIsValidated() {
        PolicyRule conditional = new PolicyRule(new StableId("conditional"), "agent:a", CAP,
                "space/*", "mode=readonly&&region=local", PolicyEffect.ALLOW,
                PolicyRisk.LOW, null, Duration.ofMinutes(5), 0);
        assertEquals(PolicyEvaluationOutcome.ALLOW,
                PolicyDecisionEngine.evaluate(version(List.of(conditional)), new PolicyAction(
                        "agent:a", CAP, "space/a/file", Map.of("mode", "readonly", "region", "local"), NOW)).outcome());
        assertEquals(PolicyEvaluationOutcome.DENY,
                PolicyDecisionEngine.evaluate(version(List.of(conditional)), new PolicyAction(
                        "agent:a", CAP, "space/a/file", Map.of("mode", "write", "region", "local"), NOW)).outcome());
        assertThrows(IllegalArgumentException.class, () -> new PolicyRule(new StableId("bad"),
                "agent:a", CAP, "space/a", "always", PolicyEffect.REQUIRE_APPROVAL,
                PolicyRisk.HIGH, null, Duration.ofMinutes(1), 0));
    }

    private static PolicyVersion version(List<PolicyRule> rules) {
        return new PolicyVersion(new PolicySetRef(POLICY, 1), ORG,
                PolicyVersionStatus.DRAFT, NOW, "test", null, rules, "", "org", 0);
    }

    private static PolicyAction action(String capability) {
        return new PolicyAction("agent:a", new StableId("cap-" + capability),
                "space/a", Map.of(), NOW);
    }

    private static PolicyRule rule(String id, String subject, String capability, String selector,
                                   PolicyEffect effect, PolicyRisk risk, String approvalRoute,
                                   int priority) {
        return new PolicyRule(new StableId(id), subject, new StableId("cap-" + capability), selector,
                "always", effect, risk, approvalRoute, Duration.ofMinutes(5), priority);
    }
}
