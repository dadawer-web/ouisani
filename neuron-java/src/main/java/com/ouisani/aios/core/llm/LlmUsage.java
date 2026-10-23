package com.ouisani.aios.core.llm;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** Provider-reported usage for one completed model response. */
public record LlmUsage(long inputTokens, long outputTokens, BigDecimal cost,
                       String currency, Instant observedAt) {
    public LlmUsage {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("LLM token counts must be non-negative");
        }
        if (cost != null && cost.signum() < 0) {
            throw new IllegalArgumentException("LLM cost must be non-negative");
        }
        if (cost != null && (currency == null || currency.isBlank())) {
            throw new IllegalArgumentException("LLM currency is required when cost is reported");
        }
        if (currency != null && currency.isBlank()) currency = null;
        observedAt = Objects.requireNonNull(observedAt, "usage observedAt must not be null");
    }

    public boolean tokensReported() {
        return true;
    }

    public boolean costReported() {
        return cost != null;
    }
}
