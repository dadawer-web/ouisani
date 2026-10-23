package com.ouisani.aios.core.memory.providers;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TokenZramProviderLimitTest {
    @Test
    void memoryPagesAreBoundedPerAgent() {
        TokenZramProvider provider = new TokenZramProvider();
        String largeMemory = "x".repeat(2_100);
        for (int i = 0; i < 160; i++) {
            provider.store("bounded-agent", MemoryRecord.legacy(largeMemory + i));
        }
        assertEquals(128, provider.pageCountForTest("bounded-agent"));
    }
}
