package com.ouisani.aios.core.controlplane.domain.mission;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Canonical executable node for a submitted Run.
 *
 * <p>A RunNode names the logical role and its capability requirements.  It
 * deliberately contains no adapter, provider or brand field; those are
 * resolved by {@code ExecutorRouter} from the durable Assignment.</p>
 */
public record RunNode(
        StableId nodeId,
        StableId roleId,
        String kind,
        String description,
        List<StableId> dependencies,
        List<CapabilityRequirement> capabilityRequirements,
        String resourceOperation
) {
    public RunNode {
        nodeId = Objects.requireNonNull(nodeId, "run node id must not be null");
        roleId = Objects.requireNonNull(roleId, "run node role id must not be null");
        kind = requiredText(kind, "run node kind");
        description = requiredText(description, "run node description");
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        dependencies.forEach(value -> Objects.requireNonNull(value,
                "run node dependency must not be null"));
        if (dependencies.contains(nodeId)) {
            throw new IllegalArgumentException("run node cannot depend on itself");
        }
        if (new HashSet<>(dependencies).size() != dependencies.size()) {
            throw new IllegalArgumentException("run node dependencies must be unique");
        }
        capabilityRequirements = capabilityRequirements == null
                ? List.of() : List.copyOf(capabilityRequirements);
        capabilityRequirements.forEach(value -> Objects.requireNonNull(value,
                "run node capability requirement must not be null"));
        resourceOperation = requiredText(resourceOperation, "run node resource operation");
    }

    /** Compatibility constructor for a read-only node with no extra capability requirement. */
    public RunNode(StableId nodeId, StableId roleId, String kind, String description,
                   List<StableId> dependencies, List<CapabilityRequirement> capabilityRequirements) {
        this(nodeId, roleId, kind, description, dependencies, capabilityRequirements, "read");
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
