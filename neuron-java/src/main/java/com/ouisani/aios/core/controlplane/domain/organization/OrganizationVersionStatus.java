package com.ouisani.aios.core.controlplane.domain.organization;

/** Lifecycle of a durable Organization configuration snapshot. */
public enum OrganizationVersionStatus {
    DRAFT,
    PUBLISHED,
    RETIRED;

    public boolean editable() {
        return this == DRAFT;
    }
}
