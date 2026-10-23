package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prevents the Memory API from regressing to raw-body or wildcard-auth transport. */
class ControlPlaneMemoryRoutesArchitectureTest {

    @Test
    void routeSerializesReferencesAndUsesNarrowCorsAndVerifiedIdentity() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneMemoryRoutes.java"));
        assertTrue(source.contains("memoryGovernance().list"));
        assertTrue(source.contains("verifiedIdentity"));
        assertTrue(source.contains("CorsSupport.apply(ctx)"));
        assertFalse(source.contains("Access-Control-Allow-Origin"));
        assertFalse(source.contains("X-Memory-Grants"));
        assertFalse(source.contains("X-Memory-Role-Ids"));
        assertFalse(source.contains("X-Memory-Run-Ids"));
        assertFalse(source.contains("\"content\""));
    }
}
