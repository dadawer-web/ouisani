package com.ouisani.aios.sdk.v1;

import java.util.Objects;
import java.util.regex.Pattern;

/** Stable public identifier; display labels are not identifiers. */
public record StableId(String value) {
    /** Matches the v1 public id schema; slash-delimited internal paths are not public IDs. */
    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

    public StableId {
        Objects.requireNonNull(value, "id must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || !FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("id must be a non-blank stable identifier");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
