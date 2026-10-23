package com.ouisani.aios.core.controlplane.domain.health;

import java.time.Duration;
import java.util.Objects;

/** Immutable monotonic heartbeat thresholds. */
public record HeartbeatWindow(Duration suspectAfter, Duration offlineAfter) {
    public HeartbeatWindow {
        suspectAfter = requirePositive(suspectAfter, "suspectAfter");
        offlineAfter = requirePositive(offlineAfter, "offlineAfter");
        long suspectNanos = nanos(suspectAfter, "suspectAfter");
        long offlineNanos = nanos(offlineAfter, "offlineAfter");
        if (offlineNanos <= suspectNanos) {
            throw new IllegalArgumentException("offlineAfter must be greater than suspectAfter");
        }
    }

    public static HeartbeatWindow defaults() {
        return new HeartbeatWindow(Duration.ofSeconds(30), Duration.ofSeconds(90));
    }

    public long suspectAfterNanos() {
        return nanos(suspectAfter, "suspectAfter");
    }

    public long offlineAfterNanos() {
        return nanos(offlineAfter, "offlineAfter");
    }

    public ExecutorHealthState stateAfter(long elapsedNanos) {
        if (elapsedNanos < 0) throw new IllegalArgumentException("elapsed heartbeat time is negative");
        if (elapsedNanos >= offlineAfterNanos()) return ExecutorHealthState.OFFLINE;
        if (elapsedNanos >= suspectAfterNanos()) return ExecutorHealthState.SUSPECT;
        return ExecutorHealthState.HEALTHY;
    }

    private static Duration requirePositive(Duration value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    private static long nanos(Duration value, String field) {
        try {
            return value.toNanos();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(field + " is too large", overflow);
        }
    }
}
