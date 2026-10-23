package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/** Pure, redacted action facts consumed by PolicyDecisionEngine. */
public record PolicyAction(
        String subject,
        StableId capabilityId,
        String resource,
        Map<String, String> attributes,
        Instant requestedAt
) {

    public PolicyAction {
        subject = requiredText(subject, "policy action subject", 256);
        capabilityId = Objects.requireNonNull(capabilityId,
                "policy action capability must not be null");
        resource = requiredText(resource, "policy action resource", 1024);
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        attributes.forEach((key, value) -> {
            requiredText(key, "policy action attribute name", 128);
            Objects.requireNonNull(value, "policy action attribute value must not be null");
        });
        requestedAt = Objects.requireNonNull(requestedAt,
                "policy action requestedAt must not be null");
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
