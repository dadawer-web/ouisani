package com.ouisani.aios.core.controlplane.domain.mission;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;

import java.util.List;
import java.util.Objects;

/** Immutable Mission identity and its organization/resource/policy contract. */
public record MissionSpec(
        StableId missionId,
        StableId organizationId,
        StableId resourceSpaceId,
        PolicySetRef policySet,
        String goal,
        List<String> artifactContract,
        List<String> acceptanceConditions
) {
    public MissionSpec {
        missionId = Objects.requireNonNull(missionId, "mission id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        resourceSpaceId = Objects.requireNonNull(resourceSpaceId,
                "resource space id must not be null");
        policySet = Objects.requireNonNull(policySet, "policy set must not be null");
        goal = requiredText(goal, "mission goal");
        artifactContract = immutableTextList(artifactContract, "artifact contract");
        acceptanceConditions = immutableTextList(acceptanceConditions,
                "acceptance condition");
    }

    private static List<String> immutableTextList(List<String> values, String field) {
        if (values == null || values.isEmpty()) return List.of();
        return values.stream().map(value -> requiredText(value, field)).toList();
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
