package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalEvidenceArchitectureTest {

    @Test
    void routesRejectUnboundedApprovalEffectsAndExposeMetadataOnlyEvidence() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ControlPlaneApiV1AdvancedRoutes.java"));
        assertTrue(source.contains("ALLOW_ONCE"));
        assertTrue(source.contains("APPROVAL_RESPONSE_UNSUPPORTED"));
        assertTrue(source.contains("APPROVAL_TTL_REQUIRED"));
        assertTrue(source.contains("/api/v1/runs/{runId}/evidence"));
        assertTrue(source.contains("/api/v1/runs/{runId}/artifacts/{artifactId}/lineage"));
        assertFalse(source.contains("ALLOW_ALWAYS"));
        assertFalse(source.contains("?token="));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("WorkflowEngine"));
        assertFalse(source.contains("Tool.call"));
    }

    @Test
    void approvalEvidenceDtosDoNotSerializeSecretsOrBodies() throws Exception {
        String dto = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/api/v1/ApiV1ApprovalEvidenceDtos.java"));
        assertTrue(dto.contains("record Approval"));
        assertTrue(dto.contains("record Evidence"));
        assertTrue(dto.contains("record Lineage"));
        assertFalse(dto.contains("Throwable"));
        assertFalse(dto.contains("byte[]"));
        assertFalse(dto.contains("secret"));
    }
}
