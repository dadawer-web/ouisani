package com.ouisani.aios.core.controlplane.domain.mission;

/** Run status exposed by the canonical Mission/Runtime read model. */
public enum RunStatus {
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
    IN_DOUBT
}
