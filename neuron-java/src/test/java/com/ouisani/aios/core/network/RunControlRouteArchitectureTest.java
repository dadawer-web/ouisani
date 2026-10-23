package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunControlRouteArchitectureTest {

    @Test
    void runControlIsAStableTransportBoundary() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java"));
        assertTrue(source.contains("/api/v1/runs/{runId}/control-state"));
        assertTrue(source.contains("/api/v1/runs/{runId}/control"));
        assertTrue(source.contains("/api/v1/runs/{runId}/resume-dispatches"));
        assertTrue(source.contains("/api/v1/runs/{runId}/resume-leases"));
        assertTrue(source.contains("/api/v1/runs/{runId}/checkpoints"));
        assertTrue(source.contains("/api/v1/runs/{runId}/resume"));
        assertTrue(source.contains("/api/v1/runs/{runId}/nodes/{nodeId}/replace-executor"));
        assertTrue(source.contains(
                "/api/v1/runs/{runId}/resume-dispatches/{dispatchId}/status"));
        assertTrue(source.contains("composition.resumeDispatches().findByRun"));
        assertTrue(source.contains("composition.resumeLeaseQuery()"));
        assertTrue(source.contains("composition.externalStatusQuery()"));
        assertTrue(source.contains("includeAcknowledged"));
        assertTrue(source.contains("Idempotency-Key"));
        assertTrue(source.contains("X-Organization-Id"));
        assertTrue(source.contains("AuthManager.instance().verifyContext"));
        assertTrue(source.contains("composition.runControls().control"));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("WorkflowEngine"));
        assertFalse(source.contains("Tool.call"));
        assertFalse(source.contains("ToolRegistry.instance"));
    }

    @Test
    void resumeDispatchQueryIsMetadataOnly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1RunControlRoutes.java"));
        String dto = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ResumeDtos.java"));
        assertTrue(source.contains("this::resume"));
        assertTrue(source.contains("composition.continuations().resume"));
        assertTrue(source.contains("composition.executorReplacements()"));
        assertFalse(source.contains("Tool.call"));
        assertFalse(dto.contains("Throwable"));
        assertTrue(dto.contains("requiresExternalConfirmation"));
        String leaseDto = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ResumeLeaseDtos.java"));
        assertTrue(leaseDto.contains("invalidationReasonCode"));
        assertTrue(leaseDto.contains("approvalCanConsume"));
        assertFalse(leaseDto.contains("AgentAdapter"));
        assertFalse(leaseDto.contains("Throwable"));
        String statusDto = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ExternalStatusDtos.java"));
        assertTrue(statusDto.contains("requiresManualResolution"));
        assertFalse(statusDto.contains("Throwable"));
        assertFalse(statusDto.contains("secret"));
    }

    @Test
    void controlDtosDoNotExposeDomainOrAdapterObjects() throws Exception {
        String dto = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1RunControlDtos.java"));
        assertTrue(dto.contains("record RunDetail"));
        assertTrue(dto.contains("budgetStatus"));
        assertTrue(dto.contains("artifactRefs"));
        assertFalse(dto.contains("WorkflowEngine"));
        assertFalse(dto.contains("AgentAdapter"));
        assertFalse(dto.contains("Throwable"));
    }
}
