package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ExecutorRouterArchitectureTest {

    @Test
    void routerDoesNotStartAdaptersOrLegacyWorkflow() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "application/ExecutorRouter.java"));
        assertFalse(source.contains("com.ouisani.aios.user.apps.omnifactory.WorkflowEngine"));
        assertFalse(source.contains("com.ouisani.aios.core.controlplane.adapter.AgentAdapter"));
        assertFalse(source.contains("com.ouisani.aios.core.tool.ToolRegistry"));
        assertFalse(source.contains("com.ouisani.aios.core.network.EventBus"));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("java.util.concurrent.Executors"));
        assertTrue(source.contains("BLOCKED_NO_EXECUTOR"));
        assertTrue(source.contains("AssignmentLease"));
        assertTrue(source.contains("PolicyLease"));
        assertTrue(source.contains("validateCallback"));
    }
}
