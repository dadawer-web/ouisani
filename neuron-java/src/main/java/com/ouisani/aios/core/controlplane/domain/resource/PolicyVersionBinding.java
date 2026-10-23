package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Durable binding metadata for a published PolicyVersion. */
public record PolicyVersionBinding(
        StableId bindingId,
        StableId organizationId,
        PolicySetRef policySet,
        String subjectScope,
        String resourceScope,
        Instant createdAt,
        String createdBy,
        PolicySetRef sourceVersion,
        String validationDigest
) {

    public PolicyVersionBinding {
        bindingId = Objects.requireNonNull(bindingId, "policy binding id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "policy binding organization must not be null");
        policySet = Objects.requireNonNull(policySet, "policy binding policy must not be null");
        subjectScope = requiredText(subjectScope, "policy subject scope", 256);
        resourceScope = requiredText(resourceScope, "policy resource scope", 1024);
        createdAt = Objects.requireNonNull(createdAt, "policy binding createdAt must not be null");
        createdBy = requiredText(createdBy, "policy binding createdBy", 256);
        if (sourceVersion != null) {
            if (sourceVersion.equals(policySet)) {
                throw new IllegalArgumentException("policy binding source cannot be itself");
            }
            if (!sourceVersion.policySetId().equals(policySet.policySetId())) {
                throw new IllegalArgumentException("policy binding source must use the same policy set");
            }
        }
        validationDigest = Objects.requireNonNull(validationDigest,
                "policy binding validation digest must not be null");
        if (!validationDigest.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("policy binding digest must be SHA-256 hex");
        }
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
