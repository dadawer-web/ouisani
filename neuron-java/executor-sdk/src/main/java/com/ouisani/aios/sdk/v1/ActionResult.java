package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;

/** Structured response from the host governance boundary. */
public record ActionResult(
        StableId actionId,
        ActionStatus status,
        StableId resultRef,
        String summary,
        StructuredError error
) {
    public enum ActionStatus { ACCEPTED, COMPLETED, REJECTED, UNKNOWN, IN_DOUBT }

    public ActionResult {
        actionId = java.util.Objects.requireNonNull(actionId, "action id must not be null");
        status = java.util.Objects.requireNonNull(status, "action status must not be null");
        if (resultRef != null && resultRef.value().isBlank()) throw new IllegalArgumentException("result reference is invalid");
        if (summary != null) {
            summary = SdkValidation.redact(SdkValidation.text(summary, "action summary"));
            if (summary.length() > 4096) throw new IllegalArgumentException("action summary is too long");
        }
    }

    public static ActionResult rejected(StableId actionId, StructuredError error) {
        return new ActionResult(actionId, ActionStatus.REJECTED, null, null,
                java.util.Objects.requireNonNull(error, "rejection error must not be null"));
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("actionId", actionId.value());
        result.put("status", status.name());
        if (resultRef != null) result.put("resultRef", resultRef.value());
        if (summary != null) result.put("summary", summary);
        if (error != null) result.put("error", error.toWire());
        return Map.copyOf(result);
    }
}
