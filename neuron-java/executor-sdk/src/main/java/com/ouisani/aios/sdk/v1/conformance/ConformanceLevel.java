package com.ouisani.aios.sdk.v1.conformance;

/**
 * Ordered, evidence-based maturity levels for an Agent Adapter.
 *
 * <p>The value is a result of the conformance run, not a free-form claim in
 * an adapter descriptor.  {@link #NONE} is used when even the connection
 * contract cannot be proven.</p>
 */
public enum ConformanceLevel {
    NONE,
    CONNECTED,
    OBSERVED,
    MANAGED,
    GOVERNED,
    RECOVERABLE;

    public boolean includes(ConformanceLevel lower) {
        return lower != null && ordinal() >= lower.ordinal();
    }
}
