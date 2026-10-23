package com.ouisani.aios.sdk.v1;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit resource/policy scope carried into every run. */
public record ResourceScope(
        StableId resourceSpaceId,
        StableId policySetId,
        int policyVersion,
        Set<String> permissions
) {
    public ResourceScope {
        resourceSpaceId = java.util.Objects.requireNonNull(resourceSpaceId, "resource space id must not be null");
        policySetId = java.util.Objects.requireNonNull(policySetId, "policy set id must not be null");
        if (policyVersion < 1) throw new IllegalArgumentException("policy version must be positive");
        permissions = SdkValidation.set(permissions, "resource permissions");
        for (String permission : permissions) SdkValidation.text(permission, "resource permission");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resourceSpaceId", resourceSpaceId.value());
        result.put("policySetId", policySetId.value());
        result.put("policyVersion", policyVersion);
        result.put("permissions", permissions.stream().sorted(Comparator.naturalOrder()).toList());
        return Map.copyOf(result);
    }
}
