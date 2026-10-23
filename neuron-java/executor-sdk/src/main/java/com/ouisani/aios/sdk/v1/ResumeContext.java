package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Explicit resume input. The host must re-authorize it before invoking an adapter. */
public record ResumeContext(
        StableId requestId,
        StableId idempotencyKey,
        StableId organizationId,
        StableId runId,
        StableId executorId,
        StableId agentInstanceId,
        ExecutionLease lease,
        Checkpoint checkpoint,
        ResourceScope resourceScope,
        Instant requestedAt,
        StableId traceId
) {
    public ResumeContext {
        requestId = java.util.Objects.requireNonNull(requestId, "resume request id must not be null");
        idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "resume idempotency key must not be null");
        organizationId = java.util.Objects.requireNonNull(organizationId, "resume organization id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "resume run id must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "resume executor id must not be null");
        agentInstanceId = java.util.Objects.requireNonNull(agentInstanceId, "resume agent instance id must not be null");
        lease = java.util.Objects.requireNonNull(lease, "resume lease must not be null");
        checkpoint = java.util.Objects.requireNonNull(checkpoint, "resume checkpoint must not be null");
        resourceScope = java.util.Objects.requireNonNull(resourceScope, "resume resource scope must not be null");
        requestedAt = java.util.Objects.requireNonNull(requestedAt, "resume time must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "resume trace id must not be null");
        if (!runId.equals(lease.runId()) || !runId.equals(checkpoint.runId())) {
            throw new IllegalArgumentException("resume run references do not match");
        }
    }

    public boolean leaseValid() {
        return lease.isValidAt(requestedAt);
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requestId", requestId.value());
        result.put("idempotencyKey", idempotencyKey.value());
        result.put("executorId", executorId.value());
        result.put("organizationId", organizationId.value());
        result.put("runId", runId.value());
        result.put("checkpointId", checkpoint.checkpointId().value());
        result.put("requestedAt", requestedAt.toString());
        return Map.copyOf(result);
    }
}
