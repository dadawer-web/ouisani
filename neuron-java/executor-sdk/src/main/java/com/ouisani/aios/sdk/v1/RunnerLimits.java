package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;

/** Resource limits an adapter can enforce locally. */
public record RunnerLimits(int maxConcurrentRuns, int maxEventBatch, long maxBudgetMillis) {
    public RunnerLimits {
        if (maxConcurrentRuns < 1 || maxEventBatch < 1 || maxBudgetMillis < 1) {
            throw new IllegalArgumentException("runner limits must be positive");
        }
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("maxConcurrentRuns", maxConcurrentRuns);
        result.put("maxEventBatch", maxEventBatch);
        result.put("maxBudgetMillis", maxBudgetMillis);
        return Map.copyOf(result);
    }
}
