package com.ouisani.aios.core.controlplane.domain.runtime;

/** Durable state machine for one logical node inside a Run. */
public enum NodeRunLifecycleState {
    PENDING,
    NOT_STARTED,
    RUNNING,
    WAITING_PROVIDER,
    FAILED_SAFE_TO_RETRY,
    INTERRUPTED,
    BLOCKED,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    IN_DOUBT;

    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED
                || this == IN_DOUBT;
    }

    /** Returns whether an explicit command may move this state to {@code next}. */
    public boolean canTransitionTo(NodeRunLifecycleState next) {
        if (next == null) return false;
        if (this == next) return true;
        return switch (this) {
            case PENDING -> next == NOT_STARTED || next == RUNNING || next == WAITING_PROVIDER
                    || next == BLOCKED
                    || next == INTERRUPTED || next == CANCELLED;
            // Some legacy adapters return a result synchronously after route
            // acquisition without emitting a separate "started" event.  The
            // result event is still an explicit durable transition, so this
            // is not an implicit success or an auto-recovery path.
            case NOT_STARTED -> next == RUNNING || next == WAITING_PROVIDER || next == SUCCEEDED
                    || next == FAILED_SAFE_TO_RETRY || next == FAILED
                    || next == IN_DOUBT || next == BLOCKED
                    || next == INTERRUPTED || next == CANCELLED;
            case RUNNING -> next == SUCCEEDED || next == WAITING_PROVIDER
                    || next == FAILED_SAFE_TO_RETRY
                    || next == FAILED || next == INTERRUPTED || next == BLOCKED
                    || next == CANCELLED || next == IN_DOUBT;
            case FAILED_SAFE_TO_RETRY -> next == NOT_STARTED || next == RUNNING
                    || next == WAITING_PROVIDER
                    || next == BLOCKED || next == INTERRUPTED || next == CANCELLED
                    || next == IN_DOUBT;
            case INTERRUPTED -> next == NOT_STARTED || next == RUNNING
                    || next == WAITING_PROVIDER
                    || next == BLOCKED || next == CANCELLED || next == IN_DOUBT;
            case BLOCKED -> next == NOT_STARTED || next == RUNNING
                    || next == WAITING_PROVIDER
                    || next == INTERRUPTED || next == CANCELLED || next == IN_DOUBT;
            case SUCCEEDED, FAILED, CANCELLED, IN_DOUBT -> false;
            case WAITING_PROVIDER -> next == NOT_STARTED || next == RUNNING
                    || next == INTERRUPTED || next == BLOCKED || next == CANCELLED
                    || next == IN_DOUBT;
        };
    }
}
