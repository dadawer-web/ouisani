package com.ouisani.aios.core.controlplane.domain.health;

import java.util.Objects;

/** Health state derived from heartbeat observations, separate from registration identity. */
public enum ExecutorHealthState {
    HEALTHY,
    SUSPECT,
    OFFLINE;

    public boolean canTransitionTo(ExecutorHealthState target) {
        Objects.requireNonNull(target, "target health state must not be null");
        if (this == target) return true;
        return switch (this) {
            case HEALTHY -> target == SUSPECT || target == OFFLINE;
            case SUSPECT -> target == HEALTHY || target == OFFLINE;
            case OFFLINE -> target == HEALTHY;
        };
    }

    /** Only a fresh healthy heartbeat may make an Executor eligible for routing. */
    public boolean acceptsAssignments() {
        return this == HEALTHY;
    }
}
