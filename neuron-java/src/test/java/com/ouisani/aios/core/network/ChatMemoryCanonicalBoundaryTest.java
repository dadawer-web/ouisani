package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Static guard for the exact legacy Chat memory migration boundary. */
class ChatMemoryCanonicalBoundaryTest {

    @Test
    void canonicalChatBranchUsesInjectedServiceAndHasNoUnscopedRecallHelper() throws Exception {
        String chat = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ChatRoutes.java"));
        String gateway = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/AppGateway.java"));

        assertTrue(chat.contains("canonicalChatMemory.recall"));
        assertTrue(chat.contains(".captureCompleted"));
        assertTrue(chat.contains(".captureFailed"));
        assertFalse(chat.contains("MemoryLifecycleRuntime.recallContext"),
                "Chat must not retain an unscoped helper that can bypass canonical context");
        assertTrue(gateway.contains("ChatRoutes.attachTo(app, canonicalMemory, canonicalEvidence)"));
    }
}
