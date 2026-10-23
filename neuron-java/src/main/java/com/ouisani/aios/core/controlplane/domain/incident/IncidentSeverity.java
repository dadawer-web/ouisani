package com.ouisani.aios.core.controlplane.domain.incident;

/** Ordered severity used for deterministic incident aggregation. */
public enum IncidentSeverity {
    INFO,
    WARNING,
    HIGH,
    CRITICAL;

    public boolean atLeast(IncidentSeverity other) {
        return ordinal() >= other.ordinal();
    }
}
