package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutorRegistryArchitectureTest {

    private static final Path REGISTRY_SOURCE = Path.of(
            "src/main/java/com/ouisani/aios/core/controlplane/application/ExecutorRegistry.java");

    @Test
    void registryDoesNotStartAgentsExecuteToolsOrDependOnTransport() throws IOException {
        String source = Files.readString(REGISTRY_SOURCE, StandardCharsets.UTF_8);
        assertTrue(source.contains("class ExecutorRegistry"));
        List<String> forbidden = List.of(
                "io.javalin", "core.network.EventBus", "AgentAdapter", "QueryEngine",
                "Tool.call", "ProcessBuilder", "Runtime.getRuntime().exec", "new Thread(");
        forbidden.forEach(token -> assertFalse(source.contains(token),
                "ExecutorRegistry must not contain runtime boundary: " + token));
    }
}
