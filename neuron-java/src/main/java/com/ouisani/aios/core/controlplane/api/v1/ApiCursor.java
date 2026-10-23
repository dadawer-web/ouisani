package com.ouisani.aios.core.controlplane.api.v1;

/** Opaque, transport-safe cursor.  Routes must not interpret it as a page number. */
public record ApiCursor(String value) {
    public ApiCursor {
        value = ApiV1Text.required(value, "cursor", 512);
        if (!value.matches("[A-Za-z0-9._:/=-]+")) {
            throw new IllegalArgumentException("cursor is invalid");
        }
    }

    public static ApiCursor initial() {
        return new ApiCursor("0");
    }
}
