package com.ouisani.aios.core.controlplane.domain.runtime;

/**
 * Durable Run lifecycle owned by the Runtime control plane.
 *
 * <p>The enum contains the process-boundary states as well as terminal
 * states.  It describes legal state changes only; it does not implement a
 * resume or recovery policy.  Callers that explicitly request a transition
 * must still satisfy the repository CAS and event checks.</p>
 */
public enum RunLifecycleState {
    SUBMITTED,
    RUNNING,
    PAUSING,
    PAUSED,
    INTERRUPTED,
    BLOCKED,
    CANCELLING,
    CANCELLED,
    SUCCEEDED,
    FAILED,
    IN_DOUBT;

    public boolean terminal() {
        return this == CANCELLED || this == SUCCEEDED || this == FAILED
                || this == IN_DOUBT;
    }

    /** Returns whether an explicit command may move this state to {@code next}. */
    public boolean canTransitionTo(RunLifecycleState next) {
        if (next == null) return false;
        if (this == next) return true;
        return switch (this) {
            case SUBMITTED -> next == RUNNING || next == PAUSING || next == PAUSED
                    || next == INTERRUPTED || next == BLOCKED || next == CANCELLING
                    || next == CANCELLED;
            case RUNNING -> next == PAUSING || next == PAUSED || next == INTERRUPTED
                    || next == BLOCKED || next == CANCELLING || next == CANCELLED
                    || next == SUCCEEDED || next == FAILED || next == IN_DOUBT;
            case PAUSING -> next == PAUSED || next == INTERRUPTED
                    || next == CANCELLING || next == CANCELLED || next == IN_DOUBT;
            case PAUSED -> next == RUNNING || next == INTERRUPTED
                    || next == CANCELLING || next == CANCELLED || next == IN_DOUBT;
            case INTERRUPTED -> next == RUNNING || next == PAUSED
                    || next == CANCELLING || next == CANCELLED || next == IN_DOUBT;
            case BLOCKED -> next == RUNNING || next == PAUSED || next == INTERRUPTED
                    || next == CANCELLING || next == CANCELLED || next == IN_DOUBT;
            case CANCELLING -> next == CANCELLED || next == INTERRUPTED
                    || next == IN_DOUBT;
            case CANCELLED, SUCCEEDED, FAILED, IN_DOUBT -> false;
        };
    }
}
