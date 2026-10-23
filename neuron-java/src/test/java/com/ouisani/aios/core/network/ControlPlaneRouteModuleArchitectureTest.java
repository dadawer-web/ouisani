package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPlaneRouteModuleArchitectureTest {

    @Test
    void appGatewayAssemblesVersionedAndLegacyRoutesAtExplicitProfileBoundaries() throws Exception {
        String gateway = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/AppGateway.java"));
        String legacy = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/LegacyControlPlaneApiAdapter.java"));

        int versioned = gateway.indexOf("ControlPlaneRouteModule.attachTo(app, controlPlane)");
        int experimentalGuard = gateway.indexOf(
                "if (profile != RuntimeProfile.EXPERIMENTAL)");
        assertTrue(versioned >= 0 && experimentalGuard > versioned,
                "v1 routes must be assembled before the legacy experimental guard");
        assertTrue(gateway.contains("LegacyControlPlaneApiAdapter.attachTo"));

        assertTrue(legacy.contains("MissionRoutes.attachTo"));
        assertTrue(legacy.contains("RunRoutes.attachTo"));
        assertTrue(legacy.contains("PermissionApprovalRoutes.attachTo"));
        assertTrue(legacy.contains("@Deprecated"));
    }
}
