package com.ouisani.aios.sdk.v1;

import java.util.Objects;

/** Version value used on every public SDK contract. */
public record SchemaVersion(int major, int minor) {
    public static final SchemaVersion V1_0 = new SchemaVersion(1, 0);

    public SchemaVersion {
        if (major < 1 || minor < 0) {
            throw new IllegalArgumentException("schema version must be positive");
        }
    }

    public static SchemaVersion parse(String value) {
        Objects.requireNonNull(value, "schema version must not be null");
        String[] parts = value.split("\\.", -1);
        if (parts.length != 2) throw new IllegalArgumentException("schema version must be major.minor");
        try {
            return new SchemaVersion(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("schema version must be numeric", error);
        }
    }

    public boolean isV1() {
        return major == 1;
    }

    public String wireValue() {
        return major + "." + minor;
    }

    @Override
    public String toString() {
        return wireValue();
    }
}
