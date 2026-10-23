package com.ouisani.aios.core.controlplane.domain.runtime;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Immutable read model of a persisted execution lease and its CAS version. */
public record ExecutionLease(
        StableId leaseId,
        StableId organizationId,
        StableId runId,
        StableId nodeId,
        StableId agentInstanceId,
        StableId assignmentId,
        StableId policyLeaseId,
        ExecutionLeaseLifecycleState state,
        Instant issuedAt,
        Instant expiresAt,
        Instant revokedAt,
        long version,
        long lastEventSequence,
        String reasonCode,
        Instant createdAt,
        Instant updatedAt
) {
    public ExecutionLease {
        leaseId = Objects.requireNonNull(leaseId);
        organizationId = Objects.requireNonNull(organizationId);
        runId = Objects.requireNonNull(runId);
        nodeId = Objects.requireNonNull(nodeId);
        agentInstanceId = Objects.requireNonNull(agentInstanceId);
        assignmentId = Objects.requireNonNull(assignmentId);
        policyLeaseId = Objects.requireNonNull(policyLeaseId);
        state = Objects.requireNonNull(state);
        issuedAt = Objects.requireNonNull(issuedAt);
        expiresAt = Objects.requireNonNull(expiresAt);
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("execution lease expiry must be after issuance");
        }
        if (revokedAt != null && revokedAt.isBefore(issuedAt)) {
            throw new IllegalArgumentException("lease revocation must not precede issuance");
        }
        if (version < 0 || lastEventSequence < 0) {
            throw new IllegalArgumentException("execution lease counters must not be negative");
        }
        createdAt = Objects.requireNonNull(createdAt);
        updatedAt = Objects.requireNonNull(updatedAt);
        reasonCode = normalize(reasonCode);
    }

    public boolean validAt(Instant at) {
        return state.validAt(at, issuedAt, expiresAt)
                && (revokedAt == null || at.isBefore(revokedAt));
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        if (!value.equals(value.trim())) throw new IllegalArgumentException("lease reason is padded");
        return value;
    }
}
