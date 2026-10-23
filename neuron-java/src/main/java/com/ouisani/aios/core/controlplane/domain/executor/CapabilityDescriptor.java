package com.ouisani.aios.core.controlplane.domain.executor;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Immutable capability declaration made by an Executor or adapter. */
public record CapabilityDescriptor(
        StableId capabilityId,
        String name,
        SchemaVersion schemaVersion,
        Set<String> operations,
        GovernanceLevel minimumGovernance
) {

    public CapabilityDescriptor {
        capabilityId = Objects.requireNonNull(capabilityId, "capability id must not be null");
        name = requireText(name, "capability name");
        schemaVersion = Objects.requireNonNull(schemaVersion, "capability schema version must not be null");
        minimumGovernance = Objects.requireNonNull(
                minimumGovernance, "minimum governance must not be null");
        operations = immutableOperations(operations);
    }

    public boolean supportsOperation(String operation) {
        return operation != null && operations.contains(operation);
    }

    private static Set<String> immutableOperations(Set<String> values) {
        if (values == null) return Set.of();
        TreeSet<String> normalized = new TreeSet<>();
        for (String value : values) normalized.add(requireText(value, "capability operation"));
        return Set.copyOf(normalized);
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
