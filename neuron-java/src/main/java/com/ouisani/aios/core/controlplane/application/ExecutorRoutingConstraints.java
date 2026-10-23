package com.ouisani.aios.core.controlplane.application;

import java.util.Objects;

/** Optional cost, latency and concurrency constraints for one routing decision. */
public record ExecutorRoutingConstraints(
        Integer maxCostUnits,
        ExecutorRoutingFacts.LatencyTier maxLatency,
        int requestedCapacity
) {

    public ExecutorRoutingConstraints {
        if (maxCostUnits != null && maxCostUnits < 0) {
            throw new IllegalArgumentException("maximum routing cost must not be negative");
        }
        maxLatency = maxLatency == null
                ? ExecutorRoutingFacts.LatencyTier.UNKNOWN : maxLatency;
        Objects.requireNonNull(maxLatency, "maximum routing latency must not be null");
        if (requestedCapacity < 1) {
            throw new IllegalArgumentException("requested routing capacity must be positive");
        }
    }

    public static ExecutorRoutingConstraints unbounded() {
        return new ExecutorRoutingConstraints(null, ExecutorRoutingFacts.LatencyTier.UNKNOWN, 1);
    }

    /**
     * Whether this request needs runtime facts that the compatibility router
     * cannot safely invent.  An unbounded request still has the canonical
     * policy/resource checks performed by {@link ExecutorRouter}; an explicit
     * cost, latency, or concurrency constraint must be evaluated against
     * observed facts.
     */
    public boolean requiresObservedFacts() {
        return maxCostUnits != null
                || maxLatency != ExecutorRoutingFacts.LatencyTier.UNKNOWN
                || requestedCapacity != 1;
    }
}
