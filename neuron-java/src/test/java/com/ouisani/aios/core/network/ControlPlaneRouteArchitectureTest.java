package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPlaneRouteArchitectureTest {

    @Test
    void legacyRoutesUseInjectedPortsAndGatewayDoesNotCallDagEngineDirectly() throws Exception {
        String missions = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/MissionRoutes.java"));
        String gateway = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/AppGateway.java"));
        assertTrue(missions.contains("MissionRoutePort"));
        assertFalse(missions.contains("MissionManager.instance()"));
        assertTrue(gateway.contains("ControlPlaneWorkflowRequestParser.parse"));
        assertFalse(gateway.contains("WorkflowEngine.getInstance()"));
        assertFalse(gateway.contains("executeDag("));

        String runs = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/RunRoutes.java"));
        assertFalse(runs.contains("WorkflowEngine.instance().controlRun"),
                "legacy Run control must not mutate WorkflowEngine directly");
        assertFalse(runs.contains("WorkflowEngine.instance().continueRun"),
                "legacy continuation must not restart WorkflowEngine directly");
        assertTrue(runs.contains("CANONICAL_RUN_CONTROL_REQUIRED"));
        assertTrue(runs.contains("CANONICAL_RUN_CONTINUATION_REQUIRED"));
    }
}
