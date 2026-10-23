package com.ouisani.aios.core.controlplane.domain.incident;

/** Stable incident categories consumed by the Control Center. */
public enum IncidentType {
    EXECUTOR_HEARTBEAT_MISSED,
    EXECUTOR_OFFLINE,
    NODE_WAITING_RECOVERY,
    ACTION_IN_DOUBT,
    PROVIDER_CIRCUIT_OPEN
}
