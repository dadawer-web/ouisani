package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPlaneApiV1AdvancedRoutesArchitectureTest {

    @Test
    void missionRunEventApprovalAndArtifactModuleUsesStableTransportBoundary() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java"));

        assertTrue(source.contains("/api/v1/organizations/{organizationId}/missions"));
        assertTrue(source.contains("/api/v1/missions/{missionId}/plans"));
        assertTrue(source.contains("/api/v1/missions/{missionId}/runs"));
        assertTrue(source.contains("/api/v1/runs\""));
        assertTrue(source.contains("/api/v1/runs/{runId}/events"));
        assertTrue(source.contains("/api/v1/approvals\""));
        assertTrue(source.contains("/api/v1/operations\""));
        assertTrue(source.contains("/api/v1/runs/{runId}/approvals"));
        assertTrue(source.contains("/api/v1/runs/{runId}/artifacts"));
        assertTrue(source.contains("/api/v1/runs/{runId}/evidence/replay"));
        assertTrue(source.contains("/api/v1/runs/{runId}/evidence/export"));
        assertTrue(source.contains("EvidenceReplayService"));
        assertTrue(source.contains("ControlPlaneEventQueryService"));
        assertTrue(source.contains("ControlPlaneCursor"));
        assertTrue(source.contains("Idempotency-Key"));
        assertTrue(source.contains("ApiErrorResponse"));
        assertTrue(source.contains("AuthManager.instance().verifyContext"));

        assertFalse(source.contains("SqliteConnectionFactory"));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("WorkflowEngine"));
        assertFalse(source.contains("Tool.call"));
    }

    @Test
    void routeModuleKeepsBAndCCompositionTogether() throws Exception {
        String module = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneRouteModule.java"));
        assertTrue(module.contains("ControlPlaneApiV1Routes.attachTo(app, composition)"));
        assertTrue(module.contains(
                "ControlPlaneApiV1AdvancedRoutes.attachTo(app, composition)"));
        assertFalse(module.contains("SqliteConnectionFactory"));
        assertFalse(module.contains("Thread.startVirtualThread"));
    }
}
