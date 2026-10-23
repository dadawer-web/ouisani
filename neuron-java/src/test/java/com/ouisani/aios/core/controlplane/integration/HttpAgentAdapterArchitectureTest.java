package com.ouisani.aios.core.controlplane.integration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HttpAgentAdapterArchitectureTest {

    @Test
    void httpAdapterUsesSecretReferenceAndValidatesTheWireBoundary() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "integration/HttpAgentAdapter.java"));
        assertTrue(source.contains("SecretRef"));
        assertTrue(source.contains("Authorization"));
        assertTrue(source.contains("schemaVersion"));
        assertTrue(source.contains("leaseId"));
        assertTrue(source.contains("seenEventIds"));
        assertTrue(source.contains("event_sequence_out_of_order"));
        assertFalse(source.contains("?token="));
        assertFalse(source.contains("AIOS-SUPER-SECRET-KEY"));
        assertFalse(source.contains("ToolRegistry.instance"));
        assertFalse(source.contains("EventBus"));
        assertFalse(source.contains("ProcessBuilder"));
        assertFalse(source.contains("localStorage"));
    }
}
