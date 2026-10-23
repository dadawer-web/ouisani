package com.ouisani.aios.sdk.v1.conformance;

/** Required black-box cases.  A higher level includes every lower-level case. */
public enum ConformanceCase {
    CONNECTED_HANDSHAKE(ConformanceLevel.CONNECTED),
    CONNECTED_HEALTH_TRACE(ConformanceLevel.CONNECTED),

    OBSERVED_EVENT_SCOPE(ConformanceLevel.OBSERVED),
    OBSERVED_CURSOR_ORDER(ConformanceLevel.OBSERVED),
    OBSERVED_RESULT_TRACE(ConformanceLevel.OBSERVED),
    OBSERVED_CROSS_RUN_EVENT_ISOLATION(ConformanceLevel.OBSERVED),

    MANAGED_EXPIRED_LEASE(ConformanceLevel.MANAGED),
    MANAGED_CANCEL_ACK(ConformanceLevel.MANAGED),
    MANAGED_CANCEL_IDEMPOTENCY(ConformanceLevel.MANAGED),
    MANAGED_FORGED_IDENTITY(ConformanceLevel.MANAGED),
    MANAGED_CAPACITY_AND_DISABLE(ConformanceLevel.MANAGED),

    GOVERNED_ACTION_GATE(ConformanceLevel.GOVERNED),
    GOVERNED_APPROVAL_BOUNDARY(ConformanceLevel.GOVERNED),
    GOVERNED_DUPLICATE_ACTION(ConformanceLevel.GOVERNED),
    GOVERNED_CAPABILITY_ESCALATION(ConformanceLevel.GOVERNED),

    RECOVERABLE_CHECKPOINT_RESUME(ConformanceLevel.RECOVERABLE),
    RECOVERABLE_RESTART_IDEMPOTENCY(ConformanceLevel.RECOVERABLE),
    RECOVERABLE_REPLACEMENT_EVIDENCE(ConformanceLevel.RECOVERABLE);

    private final ConformanceLevel level;

    ConformanceCase(ConformanceLevel level) {
        this.level = level;
    }

    public ConformanceLevel level() {
        return level;
    }
}
