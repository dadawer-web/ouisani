package com.ouisani.aios.core.controlplane.domain.mission;

/** Lifecycle of the new control-plane Mission aggregate. */
public enum MissionStatus {
    DRAFT,
    CONFIRMED,
    COMPLETED,
    BLOCKED
}
