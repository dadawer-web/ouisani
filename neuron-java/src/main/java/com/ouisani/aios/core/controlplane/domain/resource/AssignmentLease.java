package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Immutable, expiring and revocable permission to use an Executor assignment. */
public record AssignmentLease(
        StableId leaseId,
        StableId assignmentId,
        StableId runId,
        Instant issuedAt,
        Instant expiresAt,
        Instant revokedAt
) {

    public AssignmentLease {
        leaseId = Objects.requireNonNull(leaseId, "lease id must not be null");
        assignmentId = Objects.requireNonNull(assignmentId, "assignment id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        issuedAt = Objects.requireNonNull(issuedAt, "issuedAt must not be null");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("lease expiresAt must be after issuedAt");
        }
        if (revokedAt != null && revokedAt.isBefore(issuedAt)) {
            throw new IllegalArgumentException("lease revokedAt must not precede issuedAt");
        }
    }

    public boolean isValidAt(Instant instant) {
        Objects.requireNonNull(instant, "instant must not be null");
        return !instant.isBefore(issuedAt)
                && instant.isBefore(expiresAt)
                && (revokedAt == null || instant.isBefore(revokedAt));
    }

    public boolean isExpiredAt(Instant instant) {
        Objects.requireNonNull(instant, "instant must not be null");
        return !instant.isBefore(expiresAt);
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public AssignmentLease revokeAt(Instant instant) {
        Objects.requireNonNull(instant, "revocation instant must not be null");
        if (instant.isBefore(issuedAt)) {
            throw new IllegalArgumentException("revocation must not precede issuance");
        }
        if (revokedAt != null) return this;
        return new AssignmentLease(leaseId, assignmentId, runId, issuedAt, expiresAt, instant);
    }
}
