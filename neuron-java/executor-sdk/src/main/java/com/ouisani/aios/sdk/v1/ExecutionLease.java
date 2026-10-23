package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Time-bounded execution authority; an adapter must not treat it as a permanent grant. */
public record ExecutionLease(
        StableId leaseId,
        StableId runId,
        Instant issuedAt,
        Instant expiresAt,
        LeaseStatus status
) {
    public enum LeaseStatus { ACTIVE, EXPIRED, REVOKED }

    public ExecutionLease {
        leaseId = java.util.Objects.requireNonNull(leaseId, "lease id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "lease run id must not be null");
        issuedAt = java.util.Objects.requireNonNull(issuedAt, "lease issue time must not be null");
        expiresAt = java.util.Objects.requireNonNull(expiresAt, "lease expiry must not be null");
        if (!expiresAt.isAfter(issuedAt)) throw new IllegalArgumentException("lease expiry must be after issue time");
        status = java.util.Objects.requireNonNull(status, "lease status must not be null");
    }

    public boolean isValidAt(Instant instant) {
        java.util.Objects.requireNonNull(instant, "instant must not be null");
        return status == LeaseStatus.ACTIVE && !instant.isBefore(issuedAt) && instant.isBefore(expiresAt);
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("leaseId", leaseId.value());
        result.put("runId", runId.value());
        result.put("issuedAt", issuedAt.toString());
        result.put("expiresAt", expiresAt.toString());
        result.put("status", status.name());
        return Map.copyOf(result);
    }
}
