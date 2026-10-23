package com.ouisani.aios.core.controlplane.domain.common;

import java.util.Objects;

/** Immutable major/minor schema version shared by domain protocols. */
public record SchemaVersion(int major, int minor) {

    public static final SchemaVersion V1_0 = new SchemaVersion(1, 0);

    public SchemaVersion {
        if (major < 1) throw new IllegalArgumentException("schema major must be positive");
        if (minor < 0) throw new IllegalArgumentException("schema minor must not be negative");
    }

    public static SchemaVersion parse(String value) {
        Objects.requireNonNull(value, "schema version must not be null");
        String[] parts = value.trim().split("\\.", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("schema version must be <major>.<minor>");
        }
        try {
            return new SchemaVersion(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("schema version must be numeric", e);
        }
    }

    /** Whether this version can satisfy a requirement of the same major. */
    public boolean isCompatibleWith(SchemaVersion required) {
        Objects.requireNonNull(required, "required version must not be null");
        return major == required.major && minor >= required.minor;
    }

    @Override
    public String toString() {
        return major + "." + minor;
    }
}
