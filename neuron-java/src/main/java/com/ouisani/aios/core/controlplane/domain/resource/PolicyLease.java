package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/** Short-lived authorization joining organization, resource, policy and Run. */
public record PolicyLease(
        StableId leaseId,
        StableId organizationId,
        StableId runId,
        ResourceSpaceRef resourceSpace,
        PolicySetRef policySet,
        Set<String> allowedOperations,
        Instant issuedAt,
        Instant expiresAt,
        PolicyDecision decision
) {
    public PolicyLease {
        leaseId = Objects.requireNonNull(leaseId, "policy lease id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        resourceSpace = Objects.requireNonNull(resourceSpace, "resource space must not be null");
        policySet = Objects.requireNonNull(policySet, "policy set must not be null");
        allowedOperations = allowedOperations == null ? Set.of() : Set.copyOf(allowedOperations);
        allowedOperations.forEach(value -> {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException("policy lease operation is invalid");
            }
        });
        issuedAt = Objects.requireNonNull(issuedAt, "issuedAt must not be null");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("policy lease expiry must be after issuance");
        }
        decision = Objects.requireNonNull(decision, "policy decision must not be null");
    }

    public boolean isValidAt(Instant at) {
        return at != null && decision == PolicyDecision.ALLOW
                && !at.isBefore(issuedAt) && at.isBefore(expiresAt);
    }

    public boolean allows(String operation, Instant at) {
        return isValidAt(at) && operation != null && allowedOperations.contains(operation);
    }
}
