package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Deterministic, reviewable diff between two immutable policy versions. */
public record PolicyVersionDiff(
        PolicySetRef fromVersion,
        PolicySetRef toVersion,
        List<StableId> addedRuleIds,
        List<StableId> removedRuleIds,
        List<StableId> modifiedRuleIds,
        List<StableId> scopeExpansionRuleIds,
        boolean highRiskExpansion,
        boolean requiresExplicitConfirmation
) {

    public PolicyVersionDiff {
        fromVersion = Objects.requireNonNull(fromVersion, "policy diff from version must not be null");
        toVersion = Objects.requireNonNull(toVersion, "policy diff to version must not be null");
        addedRuleIds = stableIds(addedRuleIds);
        removedRuleIds = stableIds(removedRuleIds);
        modifiedRuleIds = stableIds(modifiedRuleIds);
        scopeExpansionRuleIds = stableIds(scopeExpansionRuleIds);
        if (requiresExplicitConfirmation && !highRiskExpansion) {
            throw new IllegalArgumentException("confirmation is only required for high-risk expansion");
        }
    }

    public static PolicyVersionDiff compare(PolicyVersion from, PolicyVersion to) {
        Objects.requireNonNull(from, "policy diff source must not be null");
        Objects.requireNonNull(to, "policy diff target must not be null");
        if (!from.organizationId().equals(to.organizationId())
                || !from.policySet().policySetId().equals(to.policySet().policySetId())) {
            throw new IllegalArgumentException("policy versions must share organization and policy id");
        }
        Map<StableId, PolicyRule> before = byId(from.rules());
        Map<StableId, PolicyRule> after = byId(to.rules());
        List<StableId> added = new ArrayList<>();
        List<StableId> removed = new ArrayList<>();
        List<StableId> modified = new ArrayList<>();
        List<StableId> expansions = new ArrayList<>();
        for (Map.Entry<StableId, PolicyRule> entry : after.entrySet()) {
            PolicyRule previous = before.get(entry.getKey());
            if (previous == null) {
                added.add(entry.getKey());
                if (entry.getValue().grantsAccess()) expansions.add(entry.getKey());
            } else if (!previous.equals(entry.getValue())) {
                modified.add(entry.getKey());
                if (expands(previous, entry.getValue())) expansions.add(entry.getKey());
            }
        }
        for (StableId id : before.keySet()) if (!after.containsKey(id)) removed.add(id);
        Comparator<StableId> order = Comparator.comparing(StableId::value);
        added.sort(order);
        removed.sort(order);
        modified.sort(order);
        expansions.sort(order);
        boolean highRisk = expansions.stream().anyMatch(id -> {
            PolicyRule beforeRule = before.get(id);
            PolicyRule afterRule = after.get(id);
            return (beforeRule != null && beforeRule.isHighRisk())
                    || (afterRule != null && afterRule.isHighRisk());
        });
        return new PolicyVersionDiff(from.policySet(), to.policySet(), added, removed, modified,
                expansions, highRisk, highRisk);
    }

    /** Diff for the first draft of a policy set, whose baseline is deny-all. */
    public static PolicyVersionDiff fromDenyAll(PolicyVersion to) {
        Objects.requireNonNull(to, "policy diff target must not be null");
        List<StableId> added = to.rules().stream().map(PolicyRule::ruleId)
                .sorted(Comparator.comparing(StableId::value)).toList();
        List<StableId> expansions = to.rules().stream().filter(PolicyRule::grantsAccess)
                .map(PolicyRule::ruleId)
                .sorted(Comparator.comparing(StableId::value)).toList();
        boolean highRisk = to.rules().stream().filter(rule -> expansions.contains(rule.ruleId()))
                .anyMatch(PolicyRule::isHighRisk);
        return new PolicyVersionDiff(to.policySet(), to.policySet(), added, List.of(), List.of(),
                expansions, highRisk, highRisk);
    }

    private static boolean expands(PolicyRule before, PolicyRule after) {
        if (!after.grantsAccess()) return false;
        if (!before.grantsAccess()) return true;
        if (before.effect() != after.effect()) {
            // ALLOW -> REQUIRE_APPROVAL narrows access; the reverse expands it.
            return before.effect() == PolicyEffect.REQUIRE_APPROVAL
                    && after.effect() == PolicyEffect.ALLOW;
        }
        if (before.ttl().compareTo(after.ttl()) < 0) return true;
        // Priority and arbitrary condition expressions can change which rule
        // governs a conflicting action. Without a full condition algebra,
        // classify a granting change conservatively as a possible expansion.
        if (before.priority() != after.priority()) return true;
        if (!before.condition().equals(after.condition())) return true;
        return broadensSubject(before.subject(), after.subject())
                || broadensSelector(before.resourceSelector(), after.resourceSelector())
                || broadensCondition(before.condition(), after.condition());
    }

    private static boolean broadensSubject(String before, String after) {
        return !before.equals(after) && "*".equals(after) && !"*".equals(before);
    }

    private static boolean broadensSelector(String before, String after) {
        if (before.equals(after)) return false;
        if ("*".equals(after) && !"*".equals(before)) return true;
        if (before.endsWith("*") && after.endsWith("*")) {
            return after.length() < before.length()
                    && before.startsWith(after.substring(0, after.length() - 1));
        }
        return "*".equals(after) || (after.endsWith("*") && !after.equals(before));
    }

    private static boolean broadensCondition(String before, String after) {
        return !before.equals(after) && "always".equalsIgnoreCase(after);
    }

    private static Map<StableId, PolicyRule> byId(List<PolicyRule> rules) {
        Map<StableId, PolicyRule> result = new HashMap<>();
        rules.forEach(rule -> result.put(rule.ruleId(), rule));
        return result;
    }

    private static List<StableId> stableIds(List<StableId> values) {
        List<StableId> copy = values == null ? List.of() : List.copyOf(values);
        return copy.stream().sorted(Comparator.comparing(StableId::value)).toList();
    }
}
