package com.ouisani.aios.core.controlplane.domain.incident;

/** Durable operator lifecycle for one deduplicated incident key. */
public enum IncidentStatus {
    OPEN,
    ACKNOWLEDGED,
    RESOLVED;

    /**
     * Operator lifecycle transitions.  A resolved incident can be reopened
     * only by a fresh observation of the same deduplication key; operator
     * acknowledge/resolve commands never move a resolved incident backwards.
     */
    public boolean canTransitionTo(IncidentStatus target) {
        if (target == null) throw new IllegalArgumentException("incident target status must not be null");
        if (this == target) return true;
        return switch (this) {
            case OPEN -> target == ACKNOWLEDGED || target == RESOLVED;
            case ACKNOWLEDGED -> target == RESOLVED;
            case RESOLVED -> target == OPEN;
        };
    }

    /** Terminal for operator commands; recurrence may explicitly reopen it. */
    public boolean isTerminal() {
        return this == RESOLVED;
    }
}
