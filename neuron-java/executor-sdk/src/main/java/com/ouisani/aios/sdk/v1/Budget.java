package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;

/** Per-assignment resource budget. */
public record Budget(long maxDurationMillis, int maxActions, long maxOutputBytes) {
    public Budget {
        if (maxDurationMillis < 1 || maxActions < 1 || maxOutputBytes < 1) {
            throw new IllegalArgumentException("budget values must be positive");
        }
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("maxDurationMillis", maxDurationMillis);
        result.put("maxActions", maxActions);
        result.put("maxOutputBytes", maxOutputBytes);
        return Map.copyOf(result);
    }
}
