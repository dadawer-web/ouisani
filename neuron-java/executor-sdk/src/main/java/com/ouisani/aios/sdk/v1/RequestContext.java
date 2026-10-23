package com.ouisani.aios.sdk.v1;

/** Correlation identifiers carried by every SDK transport request. */
public record RequestContext(StableId requestId, StableId traceId) {
    public RequestContext {
        requestId = java.util.Objects.requireNonNull(requestId, "request id must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "trace id must not be null");
    }
}
