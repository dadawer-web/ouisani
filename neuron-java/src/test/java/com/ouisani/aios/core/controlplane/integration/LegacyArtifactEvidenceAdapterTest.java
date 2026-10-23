package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.audit.UnifiedAuditLog;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.time.Instant;
import java.nio.file.Files;
import java.util.List;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LegacyArtifactEvidenceAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void legacyFileDescriptorUsesReferenceAndDoesNotPersistBody() {
        LegacyArtifactEvidenceAdapter adapter = new LegacyArtifactEvidenceAdapter();
        var metadata = adapter.describeLegacyFile(new StableId("legacy-artifact"),
                new StableId("legacy-org"), new StableId("legacy-run"), null, null,
                "legacy-workflow", "report.pdf", "application/pdf",
                "sha256:" + "0".repeat(64), 12,
                Instant.parse("2026-01-01T00:00:00Z"), List.of());
        assertEquals("legacy://workflow/legacy-workflow/factory/report.pdf",
                metadata.locationRef());
        assertEquals("application/pdf", metadata.mediaType());
    }

    @Test
    void legacyAuditEntriesWithoutEventIdAreNotGivenFakeIds() {
        UnifiedAuditLog.setEnabled(true);
        UnifiedAuditLog.setAuditFile(tempDir.resolve("legacy-audit.jsonl"));
        UnifiedAuditLog.resetForTesting();
        try {
            Files.writeString(tempDir.resolve("legacy-audit.jsonl"),
                    "{\"ts\":1,\"layer\":\"LEGACY\",\"decision\":\"OBSERVED\","
                            + "\"runId\":\"legacy-run\"}\n");
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        assertTrue(new LegacyArtifactEvidenceAdapter().readAuditReferences(
                UnifiedAuditLog.TimelineQuery.all()).stream()
                .noneMatch(reference -> "legacy-run".equals(reference.runId())));
    }
}
