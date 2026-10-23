package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the Local Alpha composition boundary free of legacy execution shortcuts. */
class ExecutorRunCoordinatorArchitectureTest {

    private static final Path SOURCE = Path.of(
            "src/main/java/com/ouisani/aios/core/controlplane/application/"
                    + "ExecutorRunCoordinator.java");

    @Test
    void coordinatorUsesInjectedBoundariesOnly() throws IOException {
        String source = Files.readString(SOURCE, StandardCharsets.UTF_8);
        assertTrue(source.contains("class ExecutorRunCoordinator"));
        assertTrue(source.contains("AdapterResolver"));
        assertTrue(source.contains("MissionGateway"));
        assertTrue(source.contains("DomainEventPublisher"));
        List<String> forbidden = List.of(
                "MissionManager", "core.network.EventBus", "ToolRegistry.instance()",
                "ExecutorRegistry.instance()", "Tool.call", "ProcessBuilder",
                "Runtime.getRuntime().exec", "new Thread(");
        forbidden.forEach(token -> assertFalse(source.contains(token),
                "ExecutorRunCoordinator must not bypass injected boundary: " + token));
    }
}
