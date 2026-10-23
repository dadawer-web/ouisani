package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Fully scoped start context. A runner must treat every field as part of the authorization boundary. */
public record RunnerContext(
        StableId requestId,
        StableId idempotencyKey,
        StableId organizationId,
        StableId runId,
        StableId nodeId,
        StableId agentProfileId,
        AgentInstance agentInstance,
        StableId executorId,
        Assignment assignment,
        ExecutionLease lease,
        Budget budget,
        ResourceScope resourceScope,
        Map<String, String> inputs,
        Instant requestedAt,
        StableId traceId,
        CanonicalGovernanceContext governanceContext
) {
    /** Source-compatible constructor for contexts without canonical governance references. */
    public RunnerContext(StableId requestId, StableId idempotencyKey, StableId organizationId,
                         StableId runId, StableId nodeId, StableId agentProfileId,
                         AgentInstance agentInstance, StableId executorId, Assignment assignment,
                         ExecutionLease lease, Budget budget, ResourceScope resourceScope,
                         Map<String, String> inputs, Instant requestedAt, StableId traceId) {
        this(requestId, idempotencyKey, organizationId, runId, nodeId, agentProfileId,
                agentInstance, executorId, assignment, lease, budget, resourceScope, inputs,
                requestedAt, traceId, null);
    }

    public RunnerContext {
        requestId = java.util.Objects.requireNonNull(requestId, "request id must not be null");
        idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "idempotency key must not be null");
        organizationId = java.util.Objects.requireNonNull(organizationId, "organization id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "run id must not be null");
        nodeId = java.util.Objects.requireNonNull(nodeId, "node id must not be null");
        agentProfileId = java.util.Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
        agentInstance = java.util.Objects.requireNonNull(agentInstance, "agent instance must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "executor id must not be null");
        assignment = java.util.Objects.requireNonNull(assignment, "assignment must not be null");
        lease = java.util.Objects.requireNonNull(lease, "lease must not be null");
        budget = java.util.Objects.requireNonNull(budget, "budget must not be null");
        resourceScope = java.util.Objects.requireNonNull(resourceScope, "resource scope must not be null");
        inputs = SdkValidation.safeTextMap(inputs, "runner inputs");
        requestedAt = java.util.Objects.requireNonNull(requestedAt, "requested time must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "trace id must not be null");
        if (governanceContext != null) {
            governanceContext = java.util.Objects.requireNonNull(governanceContext,
                    "governance context must not be null");
        }
        if (!organizationId.equals(assignment.organizationId())
                || !agentProfileId.equals(assignment.agentProfileId())
                || !executorId.equals(assignment.executorId())) {
            throw new IllegalArgumentException("runner identity does not match assignment");
        }
        if (!organizationId.equals(agentInstance.organizationId())
                || !runId.equals(agentInstance.runId())
                || !agentProfileId.equals(agentInstance.agentProfileId())
                || !executorId.equals(agentInstance.executorId())) {
            throw new IllegalArgumentException("runner identity does not match agent instance");
        }
        if (!runId.equals(lease.runId())) throw new IllegalArgumentException("runner run does not match lease");
    }

    public boolean executableAtRequestedTime() {
        return assignment.isValidAt(requestedAt) && lease.isValidAt(requestedAt);
    }

    public String semanticFingerprint() {
        String orderedInputs = inputs.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("&"));
        return organizationId + "|" + runId + "|" + nodeId + "|" + agentProfileId + "|" + executorId
                + "|" + assignment.assignmentId() + "|" + lease.leaseId() + "|" + resourceScope
                + "|" + orderedInputs;
    }

    public Map<String, Object> toStartWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requestId", requestId.value());
        result.put("idempotencyKey", idempotencyKey.value());
        result.put("organizationId", organizationId.value());
        result.put("runId", runId.value());
        result.put("nodeId", nodeId.value());
        result.put("agentProfileId", agentProfileId.value());
        result.put("agentInstanceId", agentInstance.agentInstanceId().value());
        result.put("executorId", executorId.value());
        result.put("assignment", assignment.toWire());
        result.put("lease", lease.toWire());
        result.put("budget", budget.toWire());
        result.put("resourceScope", resourceScope.toWire());
        result.put("inputs", inputs);
        result.put("requestedAt", requestedAt.toString());
        if (governanceContext != null) result.put("governanceContext", governanceContext.toWire());
        return Map.copyOf(result);
    }
}
