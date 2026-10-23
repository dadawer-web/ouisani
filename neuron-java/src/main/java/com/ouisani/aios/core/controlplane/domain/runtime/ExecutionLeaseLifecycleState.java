package com.ouisani.aios.core.controlplane.domain.runtime;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/** Durable state machine for one Run/Node execution lease. */
public enum ExecutionLeaseLifecycleState {
    ISSUED,
    ACTIVE,
    EXPIRED,
    REVOKED,
    RELEASED,
    IN_DOUBT;

    private Set<ExecutionLeaseLifecycleState> transitions;

    static {
        // Synchronous adapters can close an issued lease with their first
        // durable result; no implicit ACTIVE event is generated.
        ISSUED.transitions = states(ACTIVE, EXPIRED, REVOKED, RELEASED, IN_DOUBT);
        ACTIVE.transitions = states(EXPIRED, REVOKED, RELEASED, IN_DOUBT);
        EXPIRED.transitions = Set.of();
        REVOKED.transitions = Set.of();
        RELEASED.transitions = Set.of();
        IN_DOUBT.transitions = Set.of();
    }

    public boolean canTransitionTo(ExecutionLeaseLifecycleState target) {
        Objects.requireNonNull(target, "execution lease target state must not be null");
        return this == target || transitions.contains(target);
    }

    public boolean terminal() {
        return this == EXPIRED || this == REVOKED || this == RELEASED
                || this == IN_DOUBT;
    }

    public boolean validAt(java.time.Instant at, java.time.Instant issuedAt,
                           java.time.Instant expiresAt) {
        return (this == ISSUED || this == ACTIVE)
                && at != null && !at.isBefore(issuedAt) && at.isBefore(expiresAt);
    }

    private static Set<ExecutionLeaseLifecycleState> states(ExecutionLeaseLifecycleState... values) {
        EnumSet<ExecutionLeaseLifecycleState> result = EnumSet.noneOf(ExecutionLeaseLifecycleState.class);
        for (ExecutionLeaseLifecycleState value : values) result.add(value);
        return Set.copyOf(result);
    }
}
