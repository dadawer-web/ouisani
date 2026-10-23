package com.ouisani.aios.core.llm;

/**
 * Typed signal for provider-side HTTP 429 responses.
 *
 * <p>This is deliberately distinct from ordinary inference failures: callers
 * must pause work and wait for the global circuit breaker instead of invoking
 * semantic recovery or immediately retrying the same request.</p>
 */
public final class LlmRateLimitException extends RuntimeException {
    private final long retryAfterMillis;
    private final ProviderFailureCategory category;
    private final ProviderCircuitKey circuitKey;
    private final String providerRequestId;
    private final String reasonCode;

    public LlmRateLimitException(String message, long retryAfterMillis) {
        this(message, retryAfterMillis, ProviderFailureCategory.RATE_LIMITED,
                null, null, "CIRCUIT_OPEN");
    }

    public LlmRateLimitException(String message, long retryAfterMillis,
                                 ProviderFailureCategory category,
                                 ProviderCircuitKey circuitKey,
                                 String providerRequestId,
                                 String reasonCode) {
        super(message);
        this.retryAfterMillis = Math.max(0L, retryAfterMillis);
        this.category = category == null ? ProviderFailureCategory.RATE_LIMITED : category;
        this.circuitKey = circuitKey;
        this.providerRequestId = providerRequestId;
        this.reasonCode = reasonCode == null || reasonCode.isBlank()
                ? "CIRCUIT_OPEN" : reasonCode;
    }

    public long retryAfterMillis() {
        return retryAfterMillis;
    }

    public ProviderFailureCategory category() {
        return category;
    }

    public ProviderCircuitKey circuitKey() {
        return circuitKey;
    }

    public String providerRequestId() {
        return providerRequestId;
    }

    public String reasonCode() {
        return reasonCode;
    }

    public static LlmRateLimitException find(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof LlmRateLimitException limited) return limited;
            cursor = cursor.getCause();
        }
        return null;
    }
}
