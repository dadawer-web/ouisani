package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Immutable run-to-policy fact; a later publication cannot rewrite it. */
public record RunPolicyVersionBinding(
        StableId runId,
        StableId organizationId,
        PolicySetRef policySet,
        StableId bindingId,
        Instant boundAt,
        String boundBy,
        String validationDigest
) {

    public RunPolicyVersionBinding {
        runId = Objects.requireNonNull(runId, "run id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "run policy organization must not be null");
        policySet = Objects.requireNonNull(policySet, "run policy version must not be null");
        bindingId = Objects.requireNonNull(bindingId, "run policy binding id must not be null");
        boundAt = Objects.requireNonNull(boundAt, "run policy boundAt must not be null");
        boundBy = requiredText(boundBy, "run policy boundBy");
        validationDigest = Objects.requireNonNull(validationDigest,
                "run policy validation digest must not be null");
        if (!validationDigest.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("run policy digest must be SHA-256 hex");
        }
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 256) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
