package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Idempotent cancellation request scoped to one organization, executor and run. */
public record Cancellation(
        StableId requestId,
        StableId idempotencyKey,
        StableId organizationId,
        StableId executorId,
        StableId runId,
        String reason,
        Instant requestedAt,
        StableId traceId
) {
    public Cancellation {
        requestId = java.util.Objects.requireNonNull(requestId, "cancel request id must not be null");
        idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "cancel idempotency key must not be null");
        organizationId = java.util.Objects.requireNonNull(organizationId, "cancel organization id must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "cancel executor id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "cancel run id must not be null");
        reason = SdkValidation.redact(SdkValidation.text(reason, "cancel reason"));
        if (reason.length() > 512) throw new IllegalArgumentException("cancel reason is too long");
        requestedAt = java.util.Objects.requireNonNull(requestedAt, "cancel time must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "cancel trace id must not be null");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requestId", requestId.value());
        result.put("idempotencyKey", idempotencyKey.value());
        result.put("executorId", executorId.value());
        result.put("organizationId", organizationId.value());
        result.put("runId", runId.value());
        result.put("reason", reason);
        result.put("requestedAt", requestedAt.toString());
        return Map.copyOf(result);
    }

    public record Ack(
            StableId requestId,
            StableId idempotencyKey,
            StableId runId,
            OperationStatus status,
            boolean confirmed,
            StableId traceId,
            StructuredError error
    ) {
        public Ack {
            requestId = java.util.Objects.requireNonNull(requestId, "cancel response request id must not be null");
            idempotencyKey = java.util.Objects.requireNonNull(idempotencyKey, "cancel response key must not be null");
            runId = java.util.Objects.requireNonNull(runId, "cancel response run id must not be null");
            status = java.util.Objects.requireNonNull(status, "cancel response status must not be null");
            traceId = java.util.Objects.requireNonNull(traceId, "cancel response trace id must not be null");
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("requestId", requestId.value());
            result.put("idempotencyKey", idempotencyKey.value());
            result.put("runId", runId.value());
            result.put("status", status.name());
            result.put("confirmed", confirmed);
            result.put("traceId", traceId.value());
            if (error != null) result.put("error", error.toWire());
            return Map.copyOf(result);
        }
    }
}
