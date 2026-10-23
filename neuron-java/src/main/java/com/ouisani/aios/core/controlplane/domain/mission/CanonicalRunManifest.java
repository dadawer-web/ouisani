package com.ouisani.aios.core.controlplane.domain.mission;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable execution manifest consumed by the control-plane router.
 *
 * <p>The manifest is the only new WorkflowEngine input.  It carries stable
 * scope and budget data, while the selected Executor and Lease are supplied
 * separately by the router.</p>
 */
public record CanonicalRunManifest(
        StableId idempotencyKey,
        StableId organizationId,
        StableId missionId,
        StableId runId,
        long planVersion,
        StableId agentProfileId,
        StableId resourceSpaceId,
        PolicySetRef policySet,
        StableId policyBindingId,
        SchemaVersion protocolVersion,
        Duration leaseDuration,
        Duration budget,
        String traceId,
        String goal,
        List<RunNode> nodes,
        Map<String, String> inputs
) {
    public CanonicalRunManifest {
        idempotencyKey = Objects.requireNonNull(idempotencyKey,
                "run manifest idempotency key must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "run manifest organization id must not be null");
        missionId = Objects.requireNonNull(missionId, "run manifest mission id must not be null");
        runId = Objects.requireNonNull(runId, "run manifest run id must not be null");
        if (planVersion < 1) throw new IllegalArgumentException("run plan version must be positive");
        agentProfileId = Objects.requireNonNull(agentProfileId,
                "run manifest profile id must not be null");
        resourceSpaceId = Objects.requireNonNull(resourceSpaceId,
                "run manifest resource space id must not be null");
        policySet = Objects.requireNonNull(policySet, "run manifest policy set must not be null");
        policyBindingId = Objects.requireNonNull(policyBindingId,
                "run manifest policy binding id must not be null");
        protocolVersion = Objects.requireNonNull(protocolVersion,
                "run manifest protocol version must not be null");
        leaseDuration = positiveDuration(leaseDuration, "run lease duration");
        budget = positiveDuration(budget, "run budget");
        if (leaseDuration.compareTo(budget) > 0) {
            throw new IllegalArgumentException("run lease duration must not exceed budget");
        }
        traceId = requiredText(traceId, "run trace id");
        goal = requiredText(goal, "run goal");
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        if (nodes.isEmpty()) throw new IllegalArgumentException("run manifest must contain a node");
        if (new HashSet<>(nodes.stream().map(RunNode::nodeId).toList()).size() != nodes.size()) {
            throw new IllegalArgumentException("run node ids must be unique");
        }
        HashSet<StableId> nodeIds = new HashSet<>(nodes.stream().map(RunNode::nodeId).toList());
        nodes.stream().flatMap(node -> node.dependencies().stream()).forEach(dependency -> {
            if (!nodeIds.contains(dependency)) {
                throw new IllegalArgumentException("run node dependency does not name a node");
            }
        });
        inputs = immutableInputs(inputs);
    }

    /** Convenience constructor for manifests without adapter input values. */
    public CanonicalRunManifest(StableId idempotencyKey, StableId organizationId,
                                StableId missionId, StableId runId, long planVersion,
                                StableId agentProfileId, StableId resourceSpaceId,
                                PolicySetRef policySet, StableId policyBindingId,
                                SchemaVersion protocolVersion, Duration leaseDuration,
                                Duration budget, String traceId, String goal,
                                List<RunNode> nodes) {
        this(idempotencyKey, organizationId, missionId, runId, planVersion, agentProfileId,
                resourceSpaceId, policySet, policyBindingId, protocolVersion, leaseDuration,
                budget, traceId, goal, nodes, Map.of());
    }

    private static Duration positiveDuration(Duration value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    private static Map<String, String> immutableInputs(Map<String, String> values) {
        if (values == null || values.isEmpty()) return Map.of();
        java.util.LinkedHashMap<String, String> copy = new java.util.LinkedHashMap<>();
        values.forEach((key, value) -> {
            String safeKey = requiredText(key, "run input key");
            copy.put(safeKey, Objects.requireNonNull(value, "run input value must not be null"));
        });
        return Map.copyOf(copy);
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
