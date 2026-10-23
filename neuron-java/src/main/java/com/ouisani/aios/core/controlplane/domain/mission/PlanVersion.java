package com.ouisani.aios.core.controlplane.domain.mission;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Immutable, append-only plan snapshot used by future Runs. */
public record PlanVersion(
        StableId missionId,
        long version,
        PlanSource source,
        List<PlanNode> nodes
) {
    public PlanVersion {
        missionId = Objects.requireNonNull(missionId, "mission id must not be null");
        if (version < 1) throw new IllegalArgumentException("plan version must be positive");
        source = Objects.requireNonNull(source, "plan source must not be null");
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        if (nodes.isEmpty()) throw new IllegalArgumentException("plan must contain a node");
        if (new HashSet<>(nodes.stream().map(PlanNode::nodeId).toList()).size() != nodes.size()) {
            throw new IllegalArgumentException("plan node ids must be unique");
        }
        HashSet<StableId> ids = new HashSet<>(nodes.stream().map(PlanNode::nodeId).toList());
        nodes.stream().flatMap(node -> node.dependencies().stream()).forEach(dependency -> {
            if (!ids.contains(dependency)) {
                throw new IllegalArgumentException("plan dependency does not name a node");
            }
        });
    }
}
