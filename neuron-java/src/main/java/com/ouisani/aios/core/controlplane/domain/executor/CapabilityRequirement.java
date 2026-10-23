package com.ouisani.aios.core.controlplane.domain.executor;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Immutable capability need used when selecting a compatible Executor. */
public record CapabilityRequirement(
        StableId capabilityId,
        SchemaVersion schemaVersion,
        Set<String> requiredOperations,
        GovernanceLevel minimumGovernance
) {

    public CapabilityRequirement {
        capabilityId = Objects.requireNonNull(capabilityId, "capability id must not be null");
        schemaVersion = Objects.requireNonNull(schemaVersion, "required schema version must not be null");
        minimumGovernance = Objects.requireNonNull(
                minimumGovernance, "minimum governance must not be null");
        requiredOperations = immutableOperations(requiredOperations);
    }

    /** True only when ID, compatible schema, operations and governance all match. */
    public boolean isSatisfiedBy(CapabilityDescriptor descriptor) {
        if (descriptor == null || !capabilityId.equals(descriptor.capabilityId())) return false;
        if (!descriptor.schemaVersion().isCompatibleWith(schemaVersion)) return false;
        if (!descriptor.minimumGovernance().atLeast(minimumGovernance)) return false;
        return descriptor.operations().containsAll(requiredOperations);
    }

    public boolean isCompatibleWith(CapabilityDescriptor descriptor) {
        return isSatisfiedBy(descriptor);
    }

    private static Set<String> immutableOperations(Set<String> values) {
        if (values == null) return Set.of();
        TreeSet<String> normalized = new TreeSet<>();
        for (String value : values) {
            String operation = Objects.requireNonNull(value, "required operation must not be null");
            if (operation.isBlank() || !operation.equals(operation.trim())) {
                throw new IllegalArgumentException("required operation must not be blank or padded");
            }
            normalized.add(operation);
        }
        return Set.copyOf(normalized);
    }
}
