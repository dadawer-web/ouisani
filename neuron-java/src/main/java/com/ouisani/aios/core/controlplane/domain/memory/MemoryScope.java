package com.ouisani.aios.core.controlplane.domain.memory;

/** Visibility boundary of a governed memory record. */
public enum MemoryScope {
    PRIVATE,
    ROLE,
    ORGANIZATION,
    RUN;

    public boolean canBePromotedTo() {
        return this == ROLE || this == ORGANIZATION;
    }
}
