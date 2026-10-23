package com.ouisani.aios.core.llm;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmCallGateTest {
    @AfterEach
    void reset() {
        LlmCallGate.resetForTest();
    }

    @Test
    void rateLimitOpensGlobalCircuitAndPreservesTypedSignal() {
        LlmRateLimitException first = LlmCallGate.trip(429, "2", "TPM limit reached");
        assertTrue(first.retryAfterMillis() >= 2_000L);

        LlmRateLimitException queued = assertThrows(
                LlmRateLimitException.class, LlmCallGate::acquire);
        assertTrue(queued.retryAfterMillis() > 0L);
        assertNotNull(LlmRateLimitException.find(new RuntimeException("wrapped", first)));
    }
}
