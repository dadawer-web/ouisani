package com.ouisani.aios.core.controlplane.integration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyMissionGatewayArchitectureTest {

    @Test
    void ensureForRunCannotWriteThroughLegacyMissionManager() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyMissionGateway.java"));
        int start = source.indexOf("public MissionLink ensureForRun");
        int end = source.indexOf("public void observeRun", start);
        assertTrue(start >= 0 && end > start, "ensureForRun body must be present");
        String body = source.substring(start, end);
        assertTrue(body.contains("canonicalMissions.createMission"));
        assertTrue(body.contains("canonicalMissions.startRun"));
        assertFalse(body.contains("legacyMissions.ensureForRun"));
        assertFalse(body.contains("MissionManager.Mission"));
    }
}
