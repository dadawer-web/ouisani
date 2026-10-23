package com.ouisani.aios.core.controlplane.domain.action;

/**
 * Durable state of one governed side effect.
 *
 * <p>An inserted row enters {@link #EXECUTING} only after the repository has
 * atomically claimed the idempotency scope.  {@link #IN_DOUBT} is terminal for
 * automatic execution: a reconciler or an explicit human decision must settle
 * it before any further action is considered.</p>
 */
public enum ActionLedgerState {
    EXECUTING,
    COMPLETED,
    FAILED,
    IN_DOUBT,
    CANCELLED,
    UNKNOWN;

    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == IN_DOUBT
                || this == CANCELLED || this == UNKNOWN;
    }
}
