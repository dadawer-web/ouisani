package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MissionApplicationArchitectureTest {

    @Test
    void newMissionBoundaryDoesNotStartLegacyWorkflowOrOwnTransport() throws Exception {
        String service = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "application/MissionApplicationService.java"));
        String repository = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "application/MissionPlanRepository.java"));
        String migration = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/persistence/sqlite/"
                + "MissionPlanMigrations.java"));
        String source = service + repository + migration;
        assertFalse(source.contains("com.ouisani.aios.core.mission.MissionManager"));
        assertFalse(source.contains("com.ouisani.aios.user.apps.omnifactory.WorkflowEngine"));
        assertFalse(source.contains("com.ouisani.aios.core.plan.VersionedPlanStore"));
        assertFalse(source.contains("com.ouisani.aios.core.network.EventBus"));
        assertFalse(source.contains("io.javalin"));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("java.util.concurrent.Executors"));
        assertTrue(source.contains("idempotency_key"));
        assertTrue(source.contains("transactional_outbox"));
        assertTrue(source.contains("plan_versions"));
        assertTrue(source.contains("run_nodes"));
        assertTrue(source.contains("agent_instances"));
    }

    @Test
    void legacyMissionManagerIsIsolatedToAnExplicitReadAdapter() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "integration/LegacyMissionAdapter.java"));
        assertTrue(source.contains("MissionManager"));
        assertTrue(source.contains("Read-only compatibility bridge"));
        assertTrue(source.contains("legacy.get"));
    }
}
