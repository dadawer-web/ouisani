package com.ouisani.aios.core.controlplane.api.v1;

import java.util.Objects;

/** Headers and tracing metadata mapped by a route before calling an application service. */
public record ApiCommandMetadata(String idempotencyKey, String traceId) {
    public ApiCommandMetadata {
        idempotencyKey = ApiV1Text.required(idempotencyKey, "Idempotency-Key", 256);
        traceId = ApiV1Text.id(traceId, "traceId");
        if (!idempotencyKey.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) {
            throw new IllegalArgumentException("Idempotency-Key is invalid");
        }
    }
}
