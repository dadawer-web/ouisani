package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;

import java.time.Instant;
import java.util.Objects;

/**
 * Observable, non-brand-specific facts used by the deterministic Router.
 * Runtime supplies these facts; the Router never starts or probes an adapter.
 */
public record ExecutorRoutingFacts(
        int costUnits,
        LatencyTier latencyTier,
        int maxConcurrentAssignments,
        int activeAssignments,
        boolean policyEligible,
        String policyReason
) {

    public ExecutorRoutingFacts {
        if (costUnits < 0) throw new IllegalArgumentException("routing cost must not be negative");
        latencyTier = Objects.requireNonNull(latencyTier, "routing latency tier must not be null");
        if (maxConcurrentAssignments < 1) {
            throw new IllegalArgumentException("routing capacity must be positive");
        }
        if (activeAssignments < 0 || activeAssignments > maxConcurrentAssignments) {
            throw new IllegalArgumentException("active routing assignments exceed capacity");
        }
        if (!policyEligible && (policyReason == null || policyReason.isBlank())) {
            throw new IllegalArgumentException("ineligible routing facts need a reason");
        }
        policyReason = policyReason == null ? "" : policyReason.trim();
        if (!policyReason.isEmpty() && !policyReason.matches("[A-Z0-9_:-]{1,128}")) {
            throw new IllegalArgumentException("routing policy reason must be a stable code");
        }
    }

    /** Conservative compatibility facts for legacy compositions without telemetry. */
    public static ExecutorRoutingFacts unspecified() {
        return new ExecutorRoutingFacts(0, LatencyTier.UNKNOWN, Integer.MAX_VALUE, 0,
                true, "");
    }

    /**
     * Indicates that no runtime telemetry/policy decision was supplied.  The
     * values intentionally remain source-compatible with older compositions,
     * but must never satisfy an explicit cost, latency, or capacity bound.
     */
    public boolean isUnspecified() {
        return costUnits == 0
                && latencyTier == LatencyTier.UNKNOWN
                && maxConcurrentAssignments == Integer.MAX_VALUE
                && activeAssignments == 0
                && policyEligible
                && policyReason.isEmpty();
    }

    public boolean hasCapacity(int requestedAssignments) {
        return requestedAssignments > 0
                && activeAssignments <= maxConcurrentAssignments - requestedAssignments;
    }

    public enum LatencyTier {
        LOW(0),
        MEDIUM(1),
        HIGH(2),
        UNKNOWN(3);

        private final int rank;

        LatencyTier(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        public boolean within(LatencyTier maximum) {
            return maximum == null || maximum == UNKNOWN || this != UNKNOWN && rank <= maximum.rank;
        }
    }

    @FunctionalInterface
    public interface Provider {
        ExecutorRoutingFacts facts(ExecutorRegistration registration,
                                   StableId organizationId,
                                   StableId resourceSpaceId,
                                   Instant at);

        static Provider unspecified() {
            return (registration, organizationId, resourceSpaceId, at) ->
                    ExecutorRoutingFacts.unspecified();
        }
    }
}
