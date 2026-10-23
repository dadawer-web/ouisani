package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPlaneApiV1RoutesArchitectureTest {

    @Test
    void routesAreTransportOnlyAndUseTheInjectedApplicationComposition() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java"));
        assertTrue(source.contains("AuthManager.instance().verifyContext"));
        assertTrue(source.contains("ApiErrorResponse"));
        assertTrue(source.contains("composition.executorRegistry()"));
        assertTrue(source.contains("composition.organizations()"));
        assertTrue(source.contains("composition.resources()"));
        assertFalse(source.contains("SqliteConnectionFactory"));
        assertFalse(source.contains("WorkflowEngine"));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("Tool.call"));
    }

    @Test
    void policyCreateIsCanonicalFirstAndKeepsTheP1RowAsAProjection() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1Routes.java"));
        int validation = source.indexOf("validatePolicySet(value)");
        int canonicalImport = source.indexOf("importLegacyPolicyWithProjection(value");
        int projection = source.indexOf("canonical.projection()");
        assertTrue(validation >= 0, "policy resource validation must be explicit");
        assertTrue(canonicalImport > validation,
                "canonical policy import must follow preflight validation");
        assertTrue(projection > canonicalImport,
                "legacy policy projection must follow canonical import");
        assertTrue(source.contains("canonical.projection()"));
        assertTrue(source.contains("policyProjectionServiceError"));
    }

    @Test
    void gatewayOwnsV1AssemblyAndServerDoesNotCreateASecondPath() throws Exception {
        String server = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/SyscallServer.java"));
        String gateway = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/AppGateway.java"));
        assertTrue(gateway.contains("ControlPlaneRouteModule.attachTo(app, controlPlane)"));
        assertFalse(server.contains("ControlPlaneApiV1Routes.attachTo(app, controlPlaneComposition)"));
        assertFalse(server.contains(
                "ControlPlaneApiV1AdvancedRoutes.attachTo(app, controlPlaneComposition)"));
        assertTrue(server.contains("runtimeProfile == RuntimeProfile.EXPERIMENTAL"));
        assertTrue(server.contains("LegacyWorkflowEngineGateway.instance() : null"));
    }
}
