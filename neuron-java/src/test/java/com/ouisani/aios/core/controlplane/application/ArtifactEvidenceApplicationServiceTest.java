package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyDecision;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.FileArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.integration.FileResourceConnector;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ArtifactEvidenceApplicationServiceTest {

    private static final StableId ORG = new StableId("org-evd");
    private static final StableId SPACE = new StableId("space-evd");
    private static final StableId POLICY = new StableId("policy-evd");
    private static final StableId BINDING = new StableId("binding-evd");
    private static final StableId MISSION = new StableId("mission-evd");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final DomainEventPublisher PUBLISHER = event ->
            new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "fixture");

    @TempDir
    Path tempDir;

    @Test
    void metadataCreatesReadsAndSurvivesRepositoryRestart() {
        Fixture fixture = fixture();
        ArtifactEvidenceApplicationService service = service(fixture.database,
                metadata -> ArtifactContentVerifier.Verification.verifiedResult());
        ArtifactMetadata metadata = artifact(fixture.runId, "artifact-image", List.of(), "image/png");

        ArtifactEvidenceApplicationService.ArtifactResult created = service.createArtifact(metadata);
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED, created.outcome());
        assertEquals(EvidenceStatus.VERIFIED, created.value().status());
        assertEquals(ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT,
                service.createArtifact(metadata).outcome());
        assertEquals(ArtifactEvidenceApplicationService.ReadOutcome.FOUND,
                service.readArtifact(ORG, metadata.artifactId()).outcome());

        ArtifactEvidenceApplicationService restarted = service(fixture.database,
                metadata1 -> ArtifactContentVerifier.Verification.gap("NOT_RECHECKED"));
        ArtifactEvidenceApplicationService.ArtifactReadResult restored = restarted.readArtifact(
                ORG, metadata.artifactId());
        assertEquals(ArtifactEvidenceApplicationService.ReadOutcome.FOUND, restored.outcome());
        assertEquals(metadata, restored.value().metadata());
        assertEquals(EvidenceStatus.VERIFIED, restored.value().status());
    }

    @Test
    void missingContentAndDigestTamperAreExplicitEvidenceGaps() {
        Fixture fixture = fixture();
        ArtifactEvidenceApplicationService service = service(fixture.database,
                metadata -> ArtifactContentVerifier.Verification.gap("DIGEST_MISMATCH"));
        ArtifactEvidenceApplicationService.ArtifactResult result = service.createArtifact(
                artifact(fixture.runId, "artifact-tampered", List.of(), "application/pdf"));

        assertEquals(ArtifactEvidenceApplicationService.Outcome.EVIDENCE_GAP, result.outcome());
        assertEquals(EvidenceStatus.EVIDENCE_GAP, result.value().status());
        assertEquals("DIGEST_MISMATCH", result.value().verificationCode());
        assertTrue(result.value().hasEvidenceGap());
    }

    @Test
    void fileConnectorVerifiesNonCodeArtifactWithoutStoringBody() throws Exception {
        Fixture fixture = fixture();
        byte[] content = new byte[] {0, 1, 2, 3, 4};
        Files.write(fixture.resourceRoot.resolve("image.png"), content);
        PolicyLease lease = new PolicyLease(new StableId("lease-evd"), ORG, fixture.runId,
                new ResourceSpaceRef(SPACE), new PolicySetRef(POLICY, 1), Set.of("read"),
                NOW.minusSeconds(1), NOW.plusSeconds(60), PolicyDecision.ALLOW);
        FileResourceConnector connector = new FileResourceConnector(fixture.resourceSpace,
                fixture.resourceRoot);
        ArtifactEvidenceApplicationService service = service(fixture.database,
                new FileArtifactContentVerifier(connector, lease,
                        Clock.fixed(NOW, ZoneOffset.UTC)));
        ArtifactMetadata metadata = new ArtifactMetadata(new StableId("artifact-image-real"), ORG,
                fixture.runId, new StableId("agent-evd"), new StableId("executor-evd"), "image/png",
                SchemaVersion.V1_0, "resource://space-evd/image.png", sha256(content),
                content.length, NOW, List.of());

        ArtifactEvidenceApplicationService.ArtifactResult result = service.createArtifact(metadata);
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED, result.outcome());
        assertEquals("image/png", result.value().metadata().mediaType());
        assertEquals(1, count(fixture.database, "artifact_metadata", "size_bytes", content.length));
        assertEquals(1, count(fixture.database, "artifact_metadata", "artifact_id", "artifact-image-real"));
    }

    @Test
    void crossOrganizationReadAndEvidenceReferencesAreDenied() {
        Fixture fixture = fixture();
        ArtifactEvidenceApplicationService service = service(fixture.database,
                metadata -> ArtifactContentVerifier.Verification.verifiedResult());
        ArtifactMetadata metadata = artifact(fixture.runId, "artifact-scope", List.of(), "application/octet-stream");
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED,
                service.createArtifact(metadata).outcome());

        assertEquals(ArtifactEvidenceApplicationService.ReadOutcome.DENIED,
                service.readArtifact(new StableId("other-org"), metadata.artifactId()).outcome());
        EvidenceRecord missing = evidence(fixture.runId, "evidence-missing", new StableId("missing-artifact"),
                null, "no body");
        ArtifactEvidenceApplicationService.EvidenceResult gap = service.recordEvidence(missing);
        assertEquals(ArtifactEvidenceApplicationService.Outcome.EVIDENCE_GAP, gap.outcome());
        assertEquals("ARTIFACT_NOT_FOUND", gap.error().code());
        assertTrue(service.findEvidence(ORG, missing.evidenceId()).isEmpty());

        EvidenceRecord unknownAction = evidence(fixture.runId, "evidence-action", metadata.artifactId(),
                new StableId("action-not-persisted"), "action ref");
        assertEquals(ArtifactEvidenceApplicationService.Outcome.EVIDENCE_GAP,
                service.recordEvidence(unknownAction).outcome());
    }

    @Test
    void evidenceIsRedactedAndLineageReportsMissingReferences() {
        Fixture fixture = fixture();
        ArtifactEvidenceApplicationService service = service(fixture.database,
                metadata -> ArtifactContentVerifier.Verification.verifiedResult());
        ArtifactMetadata root = artifact(fixture.runId, "artifact-root", List.of(), "application/pdf");
        ArtifactMetadata child = artifact(fixture.runId, "artifact-child", List.of(root.artifactId()), "image/png");
        ArtifactMetadata broken = artifact(fixture.runId, "artifact-broken", List.of(new StableId("missing-input")),
                "application/zip");
        service.createArtifact(root);
        service.createArtifact(child);
        service.createArtifact(broken);

        EvidenceRecord record = evidence(fixture.runId, "evidence-secret", child.artifactId(), null,
                "Authorization: Bearer super-secret token=long-lived AIOS-SUPER-SECRET-KEY");
        ArtifactEvidenceApplicationService.EvidenceResult stored = service.recordEvidence(record);
        assertEquals(ArtifactEvidenceApplicationService.Outcome.CREATED, stored.outcome());
        EvidenceRecord restored = service.findEvidence(ORG, record.evidenceId()).orElseThrow();
        assertFalse(restored.summary().contains("super-secret"));
        assertFalse(restored.summary().contains("long-lived"));
        assertFalse(restored.summary().contains("AIOS-SUPER-SECRET-KEY"));
        assertTrue(restored.summary().contains("[REDACTED]"));
        assertFalse(databaseContains(fixture.database, "evidence_records", "super-secret"));

        ArtifactEvidenceApplicationService.LineageResult complete = service.queryLineage(
                ORG, child.artifactId());
        assertEquals(ArtifactEvidenceApplicationService.ReadOutcome.FOUND, complete.outcome());
        assertEquals(EvidenceStatus.VERIFIED, complete.value().status());
        ArtifactEvidenceApplicationService.LineageResult gap = service.queryLineage(
                ORG, broken.artifactId());
        assertEquals(EvidenceStatus.EVIDENCE_GAP, gap.value().status());
        assertEquals(List.of(new StableId("missing-input")), gap.value().missingReferences());
    }

    @Test
    void migrationCatalogKeepsPolicyVersionsAfterAgentMessages() {
        var migrations = com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations.all();
        assertEquals(14, migrations.stream()
                .filter(value -> value.name().equals("policy_versions"))
                .findFirst().orElseThrow().version());
        assertTrue(migrations.stream()
                .anyMatch(value -> value.name().equals("adapter_execution_evidence")));
        assertTrue(migrations.getLast().version() >= 18,
                "later additive migrations must not remove PolicyVersion or evidence migrations");
    }

    private ArtifactEvidenceApplicationService service(SqliteConnectionFactory database,
                                                        ArtifactContentVerifier verifier) {
        return new ArtifactEvidenceApplicationService(database, verifier,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ArtifactMetadata artifact(StableId runId, String id, List<StableId> inputs, String mediaType) {
        return new ArtifactMetadata(new StableId(id), ORG, runId,
                new StableId("agent-evd"), new StableId("executor-evd"), mediaType,
                SchemaVersion.V1_0, "resource://space-evd/" + id + ".bin",
                "sha256:" + "0".repeat(64), 4, NOW, inputs);
    }

    private EvidenceRecord evidence(StableId runId, String id, StableId artifactId, StableId actionId,
                                     String summary) {
        return new EvidenceRecord(new StableId(id), ORG, runId, artifactId, null, null,
                null, null, actionId, null, null, "test-evidence", summary, NOW);
    }

    private Fixture fixture() {
        Path root = tempDir.resolve("resource-root");
        try {
            Files.createDirectories(root);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("evidence.sqlite3")));
        ExecutorRegistry registry = new ExecutorRegistry(database, PUBLISHER, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, PUBLISHER, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Evidence Org", OrganizationStatus.ACTIVE));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        ResourceSpace space = new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of(), null, "test");
        resources.createResourceSpace(space);
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding(
                BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, PUBLISHER, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "evidence fixture", List.of("image.png"),
                List.of("metadata recorded")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-evd"), "fixture", "fixture", List.of()))));
        missions.confirmPlan(MISSION, 1);
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-evidence")).value();
        return new Fixture(database, root, space, run.runId());
    }

    private Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return "sha256:" + java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static long count(SqliteConnectionFactory database, String table,
                              String column, Object value) {
        return com.ouisani.aios.core.persistence.sqlite.SqliteTransaction.execute(database,
                connection -> {
                    try (var statement = connection.prepareStatement(
                            "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?")) {
                        statement.setObject(1, value);
                        try (var rows = statement.executeQuery()) {
                            rows.next();
                            return rows.getLong(1);
                        }
                    }
                });
    }

    private static boolean databaseContains(SqliteConnectionFactory database, String table,
                                            String value) {
        return com.ouisani.aios.core.persistence.sqlite.SqliteTransaction.execute(database,
                connection -> {
                    try (var statement = connection.prepareStatement(
                            "SELECT 1 FROM " + table + " WHERE summary LIKE ? OR location_ref LIKE ?")) {
                        statement.setString(1, "%" + value + "%");
                        statement.setString(2, "%" + value + "%");
                        try (var rows = statement.executeQuery()) {
                            return rows.next();
                        }
                    } catch (java.sql.SQLException ignored) {
                        return false;
                    }
                });
    }

    private record Fixture(SqliteConnectionFactory database, Path resourceRoot,
                           ResourceSpace resourceSpace, StableId runId) {
    }
}
