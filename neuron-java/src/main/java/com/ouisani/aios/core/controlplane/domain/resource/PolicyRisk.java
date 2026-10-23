package com.ouisani.aios.core.controlplane.domain.resource;

/** Risk declared by a policy rule; it is not inferred from a prompt. */
public enum PolicyRisk {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL;

    public boolean atLeast(PolicyRisk required) {
        return ordinal() >= required.ordinal();
    }
}
