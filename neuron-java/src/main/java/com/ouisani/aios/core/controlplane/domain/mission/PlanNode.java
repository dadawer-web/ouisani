package com.ouisani.aios.core.controlplane.domain.mission;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Minimal canonical node; capability routing is intentionally a later slice. */
public record PlanNode(
        StableId nodeId,
        String kind,
        String description,
        List<StableId> dependencies
) {
    public PlanNode {
        nodeId = Objects.requireNonNull(nodeId, "plan node id must not be null");
        kind = requiredText(kind, "plan node kind");
        description = requiredText(description, "plan node description");
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        dependencies.forEach(value -> Objects.requireNonNull(value,
                "plan dependency must not be null"));
        if (dependencies.contains(nodeId)) {
            throw new IllegalArgumentException("plan node cannot depend on itself");
        }
        if (new HashSet<>(dependencies).size() != dependencies.size()) {
            throw new IllegalArgumentException("plan node dependencies must be unique");
        }
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
