package com.ouisani.aios.core.controlplane.domain.health;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Durable health observation; monotonic time drives windows, wall time is audit-only. */
public record ExecutorHealthFact(
        StableId executorId,
        ExecutorHealthState state,
        long lastObservedMonotonic,
        Instant lastHeartbeatAt,
        String clockDomainId,
        String reasonCode,
        Instant stateChangedAt,
        long version,
        Instant updatedAt
) {
    public ExecutorHealthFact {
        executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        state = Objects.requireNonNull(state, "health state must not be null");
        lastHeartbeatAt = Objects.requireNonNull(lastHeartbeatAt,
                "last heartbeat wall time must not be null");
        clockDomainId = required(clockDomainId, "clock domain id");
        reasonCode = normalizeReason(reasonCode);
        stateChangedAt = Objects.requireNonNull(stateChangedAt,
                "state changed wall time must not be null");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (version < 0) throw new IllegalArgumentException("health version must not be negative");
    }

    private static String required(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank() || !result.equals(value) || result.length() > 128) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    private static String normalizeReason(String value) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (!result.equals(value) || !result.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
            throw new IllegalArgumentException("health reason code is invalid");
        }
        return result;
    }
}
