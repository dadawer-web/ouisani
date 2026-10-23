package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Point-in-time health observation with a traceable timestamp. */
public record RunnerHealth(
        StableId executorId,
        HealthState state,
        double load,
        Instant observedAt,
        StableId traceId,
        String message
) {
    public RunnerHealth {
        executorId = java.util.Objects.requireNonNull(executorId, "health executor id must not be null");
        state = java.util.Objects.requireNonNull(state, "health state must not be null");
        if (Double.isNaN(load) || load < 0 || load > 1) throw new IllegalArgumentException("health load must be between 0 and 1");
        observedAt = java.util.Objects.requireNonNull(observedAt, "health observation time must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "health trace id must not be null");
        if (message != null) {
            message = SdkValidation.redact(SdkValidation.text(message, "health message"));
            if (message.length() > 512) throw new IllegalArgumentException("health message is too long");
        }
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("executorId", executorId.value());
        result.put("state", state.name());
        result.put("load", load);
        result.put("observedAt", observedAt.toString());
        result.put("traceId", traceId.value());
        if (message != null) result.put("message", message);
        return Map.copyOf(result);
    }
}
