package com.ouisani.aios.core.llm;

import java.time.Instant;
import java.util.Objects;

/** Immutable, redacted provider circuit diagnostic and persistence DTO. */
public record ProviderCircuitSnapshot(
        ProviderCircuitKey key,
        ProviderCircuitState state,
        Instant openedAt,
        Instant retryAt,
        int consecutiveFailures,
        int probesInFlight,
        ProviderFailureCategory lastFailureCategory,
        String lastProviderRequestId,
        String lastReasonCode,
        Instant updatedAt,
        long version
) {
    public ProviderCircuitSnapshot {
        key = Objects.requireNonNull(key, "circuit key must not be null");
        state = Objects.requireNonNull(state, "circuit state must not be null");
        if (state == ProviderCircuitState.CLOSED && retryAt != null) {
            throw new IllegalArgumentException("closed circuit must not have retryAt");
        }
        if (state != ProviderCircuitState.CLOSED && retryAt == null) {
            throw new IllegalArgumentException("open circuit must have retryAt");
        }
        if (openedAt != null && retryAt != null && retryAt.isBefore(openedAt)) {
            throw new IllegalArgumentException("circuit retryAt must not precede openedAt");
        }
        if (consecutiveFailures < 0 || probesInFlight < 0 || version < 0) {
            throw new IllegalArgumentException("circuit counters must not be negative");
        }
        lastProviderRequestId = safeOptional(lastProviderRequestId, "provider request id");
        lastReasonCode = safeOptional(lastReasonCode, "reason code");
        updatedAt = Objects.requireNonNull(updatedAt, "circuit updatedAt must not be null");
    }

    public long remainingMillis(Instant now) {
        Objects.requireNonNull(now, "circuit clock time must not be null");
        if (retryAt == null) return 0L;
        return Math.max(0L, retryAt.toEpochMilli() - now.toEpochMilli());
    }

    public boolean blocking(Instant now) {
        return state != ProviderCircuitState.CLOSED && remainingMillis(now) > 0L;
    }

    private static String safeOptional(String value, String field) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (!result.equals(value) || result.length() > 256
                || !result.matches("[A-Za-z0-9][A-Za-z0-9._:@/-]*")) {
            throw new IllegalArgumentException(field + " is not safe");
        }
        return result;
    }
}
