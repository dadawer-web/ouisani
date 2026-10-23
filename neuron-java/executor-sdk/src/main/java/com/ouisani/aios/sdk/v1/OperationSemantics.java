package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;

/** Stable timeout, retry and cancellation semantics advertised by an adapter. */
public record OperationSemantics(
        long timeoutMillis,
        RetryMode retryMode,
        int maxAttempts,
        long backoffMillis,
        boolean idempotent,
        boolean supportsCancellation,
        Integer maxEventBatch
) {
    public enum RetryMode { NEVER, SAFE_ONLY, BOUNDED }

    public OperationSemantics {
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeout must be positive");
        retryMode = java.util.Objects.requireNonNull(retryMode, "retry mode must not be null");
        if (maxAttempts < 1 || maxAttempts > 5) throw new IllegalArgumentException("attempts must be between 1 and 5");
        if (backoffMillis < 0) throw new IllegalArgumentException("backoff must not be negative");
        if (maxEventBatch != null && maxEventBatch < 1) throw new IllegalArgumentException("event batch must be positive");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timeoutMillis", timeoutMillis);
        result.put("retryMode", retryMode.name());
        result.put("maxAttempts", maxAttempts);
        result.put("backoffMillis", backoffMillis);
        result.put("idempotent", idempotent);
        result.put("supportsCancellation", supportsCancellation);
        if (maxEventBatch != null) result.put("maxEventBatch", maxEventBatch);
        return Map.copyOf(result);
    }
}
