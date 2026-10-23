package com.ouisani.aios.core.controlplane.api.v1;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Stable error body shared by every /api/v1 route. */
public record ApiError(
        String code,
        String message,
        boolean retryable,
        String traceId,
        Map<String, String> details
) {
    public ApiError {
        code = ApiV1Text.code(code, "error code");
        message = ApiV1Text.redact(ApiV1Text.required(message, "error message", 2000));
        traceId = ApiV1Text.id(traceId, "traceId");
        details = immutableDetails(details);
    }

    public static ApiError of(String code, String message, boolean retryable, String traceId) {
        return new ApiError(code, message, retryable, traceId, Map.of());
    }

    private static Map<String, String> immutableDetails(Map<String, String> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, String> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> copy.put(
                ApiV1Text.required(key, "error detail key", 128),
                ApiV1Text.redact(Objects.requireNonNull(value, "error detail value must not be null"))));
        return Map.copyOf(copy);
    }
}
