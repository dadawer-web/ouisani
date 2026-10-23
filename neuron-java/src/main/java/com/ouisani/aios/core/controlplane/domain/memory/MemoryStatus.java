package com.ouisani.aios.core.controlplane.domain.memory;

/** Durable lifecycle of one immutable memory version. */
public enum MemoryStatus {
    CANDIDATE,
    ACTIVE,
    CONFLICTED,
    SUPERSEDED,
    EXPIRED,
    TOMBSTONED,
    TOMBSTONE_INDEX_PENDING;

    public boolean visibleByDefault() {
        // Conflicts must remain visible so an unresolved governance decision
        // cannot look like a healthy, silently selected memory.
        return this == CANDIDATE || this == ACTIVE || this == CONFLICTED;
    }
}
