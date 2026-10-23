package com.ouisani.aios.core.controlplane.domain.organization;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;

import java.util.List;
import java.util.Objects;

/** Immutable responsibility and capability requirements for an Organization role. */
public record RoleDefinition(
        StableId roleId,
        StableId organizationId,
        String name,
        String description,
        List<CapabilityRequirement> capabilityRequirements
) {

    public RoleDefinition {
        roleId = Objects.requireNonNull(roleId, "role id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        name = requireText(name, "role name");
        description = description == null ? "" : description;
        capabilityRequirements = immutableRequirements(capabilityRequirements);
    }

    public boolean requires(CapabilityRequirement requirement) {
        return requirement != null && capabilityRequirements.contains(requirement);
    }

    private static List<CapabilityRequirement> immutableRequirements(
            List<CapabilityRequirement> values) {
        if (values == null) return List.of();
        return values.stream()
                .map(value -> Objects.requireNonNull(value, "capability requirement must not be null"))
                .toList();
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
