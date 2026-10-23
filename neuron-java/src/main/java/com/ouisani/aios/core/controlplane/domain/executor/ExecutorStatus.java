package com.ouisani.aios.core.controlplane.domain.executor;

import java.util.Locale;
import java.util.Objects;

/** Lifecycle/health state of a registered Executor. */
public enum ExecutorStatus {
    REGISTERING,
    AVAILABLE,
    DEGRADED,
    QUARANTINED,
    OFFLINE,
    DISABLED;

    /**
     * Compatibility aliases for the names used by the initial P0 domain
     * contract.  They are fields, rather than additional enum values, so the
     * persisted and wire state machine has one canonical vocabulary.
     */
    @Deprecated
    public static final ExecutorStatus REGISTERED = REGISTERING;

    @Deprecated
    public static final ExecutorStatus ISOLATED = QUARANTINED;

    public boolean canTransitionTo(ExecutorStatus target) {
        Objects.requireNonNull(target, "target status must not be null");
        return switch (this) {
            case REGISTERING -> target == AVAILABLE;
            case AVAILABLE -> target == DEGRADED || target == QUARANTINED
                    || target == OFFLINE || target == DISABLED;
            case DEGRADED -> target == AVAILABLE || target == QUARANTINED
                    || target == OFFLINE || target == DISABLED;
            case QUARANTINED -> target == OFFLINE || target == DISABLED;
            case OFFLINE -> target == AVAILABLE || target == QUARANTINED || target == DISABLED;
            case DISABLED -> false;
        };
    }

    public boolean acceptsAssignments() {
        return this == AVAILABLE;
    }

    public static ExecutorStatus fromValue(String value) {
        Objects.requireNonNull(value, "executor status must not be null");
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if ("REGISTERED".equals(normalized)) return REGISTERING;
        if ("ISOLATED".equals(normalized)) return QUARANTINED;
        try {
            return valueOf(normalized);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown executor status", e);
        }
    }
}
