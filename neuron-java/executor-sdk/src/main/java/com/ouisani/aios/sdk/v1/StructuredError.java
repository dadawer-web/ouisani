package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Public, transport-neutral error. It intentionally contains no exception object. */
public record StructuredError(
        String code,
        String message,
        boolean retryable,
        Map<String, String> details,
        StableId traceId
) {
    public StructuredError {
        code = SdkValidation.code(code, "error code");
        message = SdkValidation.redact(SdkValidation.text(message, "error message"));
        if (message.length() > 512) throw new IllegalArgumentException("error message is too long");
        details = SdkValidation.safeTextMap(details, "error details");
        traceId = Objects.requireNonNull(traceId, "error trace id must not be null");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", code);
        result.put("message", message);
        result.put("retryable", retryable);
        result.put("traceId", traceId.value());
        if (!details.isEmpty()) result.put("details", details);
        return Map.copyOf(result);
    }
}
