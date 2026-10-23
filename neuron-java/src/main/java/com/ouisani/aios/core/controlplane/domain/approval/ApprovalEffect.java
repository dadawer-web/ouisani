package com.ouisani.aios.core.controlplane.domain.approval;

import java.util.Locale;

/** Safe, single-action approval effect.  There is deliberately no permanent allow effect. */
public enum ApprovalEffect {
    DENY,
    ALLOW_ONCE;

    public static ApprovalEffect safeValueOf(String value) {
        if (value == null || value.isBlank()) return DENY;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return DENY;
        }
    }
}
