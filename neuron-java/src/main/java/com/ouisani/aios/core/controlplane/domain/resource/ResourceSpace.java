package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;

/** A named resource boundary; physical file access is owned by a connector. */
public record ResourceSpace(
        StableId resourceSpaceId,
        StableId organizationId,
        String connectorType,
        String rootLocator,
        boolean readOnly,
        boolean writeAllowed,
        List<String> prohibitedRanges,
        SecretRef secretRef,
        String retentionPolicy
) {
    public ResourceSpace {
        resourceSpaceId = Objects.requireNonNull(resourceSpaceId,
                "resource space id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        connectorType = requiredText(connectorType, "connector type");
        rootLocator = requiredText(rootLocator, "root locator");
        if (readOnly && writeAllowed) {
            throw new IllegalArgumentException("read-only resource cannot allow writes");
        }
        prohibitedRanges = immutableRanges(prohibitedRanges);
        retentionPolicy = requiredText(retentionPolicy, "retention policy");
    }

    private static List<String> immutableRanges(List<String> values) {
        if (values == null || values.isEmpty()) return List.of();
        return values.stream().map(value -> requiredText(value, "prohibited range")).toList();
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
