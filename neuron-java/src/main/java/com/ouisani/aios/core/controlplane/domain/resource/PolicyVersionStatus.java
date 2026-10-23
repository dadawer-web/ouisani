package com.ouisani.aios.core.controlplane.domain.resource;

/** Lifecycle of an immutable policy version. */
public enum PolicyVersionStatus {
    DRAFT,
    PUBLISHED,
    RETIRED;

    public boolean editable() {
        return this == DRAFT;
    }
}
