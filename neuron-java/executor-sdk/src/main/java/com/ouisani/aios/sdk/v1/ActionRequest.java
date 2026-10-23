package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** A request for a host-governed action; it is not an instruction to execute locally. */
public record ActionRequest(
        StableId actionId,
        StableId idempotencyKey,
        StableId capabilityId,
        String operation,
        String actionDigest,
        String target,
        Map<String, String> inputSummary
) {
    public ActionRequest {
        actionId = Objects.requireNonNull(actionId, "action id must not be null");
        idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotency key must not be null");
        capabilityId = Objects.requireNonNull(capabilityId, "capability id must not be null");
        operation = SdkValidation.text(operation, "action operation");
        if (operation.length() > 128) throw new IllegalArgumentException("action operation is too long");
        actionDigest = SdkValidation.digest(actionDigest, "action digest");
        target = SdkValidation.redact(SdkValidation.text(target, "action target"));
        if (target.length() > 1024) throw new IllegalArgumentException("action target is too long");
        inputSummary = SdkValidation.safeTextMap(inputSummary, "action input summary");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("actionId", actionId.value());
        result.put("idempotencyKey", idempotencyKey.value());
        result.put("capabilityId", capabilityId.value());
        result.put("operation", operation);
        result.put("actionDigest", actionDigest);
        result.put("target", target);
        result.put("inputSummary", inputSummary);
        return Map.copyOf(result);
    }
}
