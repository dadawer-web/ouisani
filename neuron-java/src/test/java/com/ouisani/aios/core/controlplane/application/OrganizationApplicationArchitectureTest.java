package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class OrganizationApplicationArchitectureTest {

    @Test
    void organizationSliceDoesNotOwnTransportToolsOrLegacyTeamState() throws Exception {
        String service = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "application/OrganizationApplicationService.java"));
        String repository = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "application/OrganizationRepository.java"));
        String migration = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/persistence/sqlite/"
                + "OrganizationMigrations.java"));
        String source = service + repository + migration;
        assertFalse(source.contains("Javalin"));
        assertFalse(source.contains("HttpClient"));
        assertFalse(source.contains("Tool.call"));
        assertFalse(source.contains("ProcessBuilder"));
        assertFalse(source.contains("TeamRegistry"));
        assertFalse(source.contains("MissionManager"));
        assertFalse(source.contains("DELETE FROM"));
        assertTrue(source.contains("VERSION_CONFLICT"));
        assertTrue(source.contains("evidenceReferencesPreserved"));
        assertTrue(source.contains("version = version + 1"));
        assertTrue(source.contains("executor_registry"));
    }
}
