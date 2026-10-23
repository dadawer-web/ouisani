package com.ouisani.aios.core.controlplane.api.v1;

import java.util.Objects;

/** Explicit wrapper prevents a domain exception/object from being serialized. */
public record ApiErrorResponse(ApiError error) {
    public ApiErrorResponse {
        error = Objects.requireNonNull(error, "api error must not be null");
    }
}
