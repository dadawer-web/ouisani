package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Versioned, deny-by-default policy definition. */
public record PolicySet(
        PolicySetRef policySet,
        StableId organizationId,
        Set<String> allowedOperations,
        Set<StableId> resourceSpaceIds
) {
    public PolicySet {
        policySet = Objects.requireNonNull(policySet, "policy set must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        allowedOperations = immutableOperations(allowedOperations);
        resourceSpaceIds = resourceSpaceIds == null ? Set.of() : Set.copyOf(resourceSpaceIds);
        resourceSpaceIds.forEach(value -> Objects.requireNonNull(value,
                "resource space id must not be null"));
    }

    public boolean allows(StableId resourceSpaceId, String operation) {
        return resourceSpaceId != null && operation != null
                && resourceSpaceIds.contains(resourceSpaceId)
                && allowedOperations.contains(operation);
    }

    private static Set<String> immutableOperations(Set<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        return values.stream().map(value -> {
            String result = Objects.requireNonNull(value, "operation must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException("operation must not be blank or padded");
            }
            return result;
        }).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
