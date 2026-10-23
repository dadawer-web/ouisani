package com.ouisani.aios.core.controlplane.integration;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuiltinQueryAgentAdapterArchitectureTest {

    private static final Path SOURCE = Path.of(
            "src/main/java/com/ouisani/aios/core/controlplane/integration/"
                    + "BuiltinQueryAgentAdapter.java");

    @Test
    void adapterDoesNotOwnRegistryTransportOrASecondExecutionPath() throws IOException {
        String source = Files.readString(SOURCE, StandardCharsets.UTF_8);
        assertTrue(source.contains("new QueryEngine"));
        assertTrue(source.contains("tools, false, 12"),
                "production factory must disable QueryEngine global tools");
        List<String> forbidden = List.of(
                "ExecutorRegistry", "io.javalin", "core.network.EventBus",
                "ToolRegistry.instance()", "Runtime.getRuntime().exec", "ProcessBuilder",
                "new Thread(");
        forbidden.forEach(token -> assertFalse(source.contains(token),
                "BuiltinQueryAgentAdapter must not own boundary: " + token));
    }
}
