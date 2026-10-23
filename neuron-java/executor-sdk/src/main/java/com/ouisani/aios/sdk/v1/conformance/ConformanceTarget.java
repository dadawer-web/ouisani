package com.ouisani.aios.sdk.v1.conformance;

import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.spi.AgentRunner;

import java.time.Instant;
import java.util.Set;

/**
 * Factory for one black-box conformance session.  A fresh session keeps test
 * cases independent and prevents a previous case from making a later case
 * appear green through in-memory state.
 */
public interface ConformanceTarget {
    String implementationId();

    ConformanceSession open(String caseId, boolean blocking);

    interface ConformanceSession extends AgentRunner, AutoCloseable {
        /** Creates a fully scoped context.  expired=true must return an expired lease. */
        RunnerContext context(String suffix, Instant requestedAt, boolean expired);

        /** Runs a target-specific probe through the same public operation boundary. */
        default ConformanceProbeResult probe(ConformanceCase testCase) {
            return ConformanceProbeResult.fail("probe not implemented: " + testCase.name());
        }

        /** Values that must never occur in a report or protocol output. */
        default Set<String> sensitiveValues() {
            return Set.of();
        }

        @Override
        default void close() {
        }
    }
}
