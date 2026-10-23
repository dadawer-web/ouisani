package com.ouisani.aios.core.controlplane.domain.executor;

import java.util.Locale;
import java.util.Objects;

/** Honest maturity of the governance boundary around an Executor. */
public enum GovernanceLevel {
    CONNECTED,
    OBSERVED,
    MANAGED,
    GOVERNED,
    RECOVERABLE;

    public boolean atLeast(GovernanceLevel required) {
        Objects.requireNonNull(required, "required governance level must not be null");
        return ordinal() >= required.ordinal();
    }

    public static GovernanceLevel fromValue(String value) {
        Objects.requireNonNull(value, "governance level must not be null");
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown governance level", e);
        }
    }
}
