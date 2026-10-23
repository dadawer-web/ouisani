package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.integration.LegacyArtifactEvidenceAdapter;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ArtifactEvidenceArchitectureTest {

    private static final Path MAIN = Path.of("src/main/java/com/ouisani/aios/core/controlplane");

    @Test
    void domainAndApplicationBoundaryDoNotReadContentOrDependOnTransport() throws Exception {
        String metadata = Files.readString(MAIN.resolve("domain/evidence/ArtifactMetadata.java"));
        String evidence = Files.readString(MAIN.resolve("domain/evidence/EvidenceRecord.java"));
        String service = Files.readString(MAIN.resolve("application/ArtifactEvidenceApplicationService.java"));
        String artifactRepo = Files.readString(MAIN.resolve("application/ArtifactMetadataRepository.java"));
        String evidenceRepo = Files.readString(MAIN.resolve("application/EvidenceRepository.java"));
        for (String source : new String[] {metadata, evidence, service, artifactRepo, evidenceRepo}) {
            assertFalse(source.contains("io.javalin"));
            assertFalse(source.contains("EventBus"));
            assertFalse(source.contains("QueryEngine"));
            assertFalse(source.contains("ProcessBuilder"));
            assertFalse(source.contains("Files."), "metadata boundary must not read file content");
        }
    }

    @Test
    void sqliteSchemaStoresReferencesNotBodiesOrJavaSerialization() throws Exception {
        String migration = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/persistence/sqlite/ArtifactEvidenceMigrations.java"));
        assertFalse(migration.contains("BLOB"));
        assertFalse(migration.contains("java_serialization"));
        assertFalse(migration.contains("Throwable"));
        assertTrue(migration.contains("location_ref"));
        assertTrue(migration.contains("content_digest"));
        assertTrue(migration.contains("artifact_lineage"));
        assertTrue(migration.contains("evidence_records"));
    }

    @Test
    void artifactAndEvidenceContractsAreImmutableRecords() {
        assertTrue(ArtifactMetadata.class.isRecord());
        assertTrue(EvidenceRecord.class.isRecord());
        assertTrue(com.ouisani.aios.core.controlplane.domain.evidence.ArtifactLineage.class.isRecord());
    }

    @Test
    void legacyCompatibilityIsReadOnlyAndDoesNotCreateSecondRoute() throws Exception {
        String route = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ArtifactRoutes.java"));
        assertTrue(route.contains("GET /api/artifacts/{workflowId}"));
        assertFalse(route.contains("POST /api/artifacts"));
        String adapter = Files.readString(MAIN.resolve("integration/LegacyArtifactEvidenceAdapter.java"));
        assertFalse(adapter.contains("ArtifactEvidenceApplicationService"));
        assertTrue(adapter.contains("UnifiedAuditLog.query"));
        assertTrue(adapter.contains("never invents"));
        assertNotNull(new LegacyArtifactEvidenceAdapter());
    }
}
