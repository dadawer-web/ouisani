package com.ouisani.aios.core.controlplane.domain.organization;

import java.util.Locale;
import java.util.Objects;

/** Lifecycle state of a digital Organization. */
public enum OrganizationStatus {
    ACTIVE,
    SUSPENDED,
    ARCHIVED;

    public boolean canTransitionTo(OrganizationStatus target) {
        Objects.requireNonNull(target, "target status must not be null");
        return switch (this) {
            case ACTIVE -> target == SUSPENDED || target == ARCHIVED;
            case SUSPENDED -> target == ACTIVE || target == ARCHIVED;
            case ARCHIVED -> false;
        };
    }

    public static OrganizationStatus fromValue(String value) {
        Objects.requireNonNull(value, "organization status must not be null");
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown organization status", e);
        }
    }
}
