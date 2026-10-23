package com.ouisani.aios.core.controlplane.domain.common;

import java.util.Objects;

/**
 * Stable control-plane identifier.
 *
 * <p>An identifier is supplied by the caller and is never derived from a
 * display name.  The deliberately small wire-safe alphabet keeps IDs safe to
 * use in logs, event keys and future URLs without making the domain depend on
 * a transport or persistence implementation.</p>
 */
public record StableId(String value) {

    private static final int MAX_LENGTH = 128;

    public StableId {
        value = Objects.requireNonNull(value, "id must not be null");
        if (!value.equals(value.trim())) {
            throw new IllegalArgumentException("id must not have leading or trailing whitespace");
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (value.length() > MAX_LENGTH || !value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) {
            throw new IllegalArgumentException("id contains unsupported characters or is too long");
        }
    }

    public static StableId of(String value) {
        return new StableId(value);
    }

    /** Alias for adapters that receive an ID from an external protocol. */
    public static StableId parse(String value) {
        return new StableId(value);
    }
}
