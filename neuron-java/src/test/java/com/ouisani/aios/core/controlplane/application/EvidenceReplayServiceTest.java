package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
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
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceReplayServiceTest {

    private static final StableId ORG = new StableId("org-replay");
    private static final StableId OTHER_ORG = new StableId("org-replay-other");
    private static final StableId SPACE = new StableId("space-replay");
    private static final StableId POLICY = new StableId("policy-replay");
    private static final StableId BINDING = new StableId("binding-replay");
    private static final StableId MISSION = new StableId("mission-replay");
    private static final Instant NOW = Instant.parse("2026-08-28T00:00:00Z");

    private static final DomainEventPublisher PUBLISHER = event ->
            new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "fixture");

    @TempDir
    Path tempDir;

    @Test
    void replayIsReadOnlyScopedAndHasStableChecksumAfterRestart() {
        Fixture fixture = fixture();
        byte[] content = "safe evidence".getBytes(StandardCharsets.UTF_8);
        ArtifactMetadata artifact = artifact(fixture.runId, "artifact-replay", content, "text/plain");
        new ArtifactEvidenceApplicationService(fixture.database,
                metadata -> com.ouisani.aios.core.controlplane.integration
                        .FileArtifactContentVerifier.Verification.verifiedResult(),
                fixedClock()).createArtifact(artifact);
        appendTimeline(fixture.database, fixture.runId, "event-replay-1", "read");

        EvidenceReplayService service = new EvidenceReplayService(fixture.database, fixedClock(),
                metadata -> ArtifactContentReader.ReadResult.available(content));
        EvidenceReplayService.ReplayResult first = service.replay(
                new EvidenceReplayService.ReplayRequest(ORG, fixture.runId));
        EvidenceReplayService.ReplayResult second = new EvidenceReplayService(
                fixture.database, fixedClock(), metadata -> ArtifactContentReader.ReadResult.available(content))
                .replay(new EvidenceReplayService.ReplayRequest(ORG, fixture.runId));

        assertEquals(EvidenceReplayService.ReplayOutcome.FOUND, first.outcome());
        assertEquals(first.bundle().bundleChecksum(), second.bundle().bundleChecksum());
        assertTrue(EvidenceReplayService.hasValidChecksum(first.bundle()));
        assertTrue(EvidenceReplayService.hasValidChecksum(second.bundle()));
        assertTrue(first.bundle().verification().readOnly());
        assertFalse(first.bundle().timeline().isEmpty());
        assertTrue(first.bundle().gaps().stream()
                .anyMatch(value -> value.code().equals("ARTIFACT_RETENTION_MISSING")));
        assertFalse(first.bundle().artifacts().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> EvidenceReplayService.toStableMap(first.bundle()).put("runId", "other"));
    }

    @Test
    void replayRejectsCrossOrganizationAccessWithoutReadingFacts() {
        Fixture fixture = fixture();
        EvidenceReplayService service = new EvidenceReplayService(fixture.database, fixedClock());

        EvidenceReplayService.ReplayResult result = service.replay(
                new EvidenceReplayService.ReplayRequest(OTHER_ORG, fixture.runId));

        assertEquals(EvidenceReplayService.ReplayOutcome.DENIED, result.outcome());
        assertEquals("ORGANIZATION_SCOPE_DENIED", result.reasonCode());
    }

    @Test
    void timelineDeduplicatesSameEventIdAndReportsConflictsAndGaps() {
        EventEnvelope first = event("event-duplicate", 1, "first");
        EventEnvelope same = event("event-duplicate", 1, "first");
        EventEnvelope conflict = event("event-duplicate", 1, "changed");
        EventEnvelope later = event("event-later", 3, "later");

        EvidenceReplayService.TimelineInspection inspection = EvidenceReplayService.inspectTimeline(
                List.of(first, same, conflict, later));

        assertEquals(2, inspection.entries().size());
        assertEquals(2, inspection.duplicateEventCount());
        assertTrue(inspection.gaps().stream()
                .anyMatch(value -> value.code().equals("TIMELINE_EVENT_CONFLICT")));
        assertTrue(inspection.gaps().stream()
                .anyMatch(value -> value.code().equals("TIMELINE_SEQUENCE_GAP")));
        assertEquals(List.of(1L, 3L), inspection.entries().stream()
                .map(EvidenceReplayService.TimelineEntry::sequence).toList());
    }

    @Test
    void exportIsDeterministicRedactedAndAudited() throws Exception {
        Fixture fixture = fixture();
        byte[] content = "Authorization: Bearer super-secret token=private".getBytes(StandardCharsets.UTF_8);
        ArtifactMetadata artifact = artifact(fixture.runId, "artifact-export", content, "text/plain");
        new ArtifactEvidenceApplicationService(fixture.database,
                metadata -> com.ouisani.aios.core.controlplane.integration
                        .FileArtifactContentVerifier.Verification.verifiedResult(),
                fixedClock()).createArtifact(artifact);
        EvidenceReplayService service = new EvidenceReplayService(fixture.database, fixedClock(),
                metadata -> ArtifactContentReader.ReadResult.available(content));
        EvidenceReplayService.ExportRequest request = new EvidenceReplayService.ExportRequest(
                ORG, fixture.runId, "operator-replay", "RUN_DEFAULT", false, true);

        EvidenceReplayService.ExportResult first = service.export(request);
        EvidenceReplayService.ExportResult second = service.export(request);
        assertEquals(first.manifestDigest(), second.manifestDigest());
        assertEquals(first.manifest(), second.manifest());
        assertTrue(first.manifest().contains("\"privateMemory\":\"REDACTED\""));
        assertFalse(first.manifest().contains("super-secret"));

        Path output = tempDir.resolve("export-output");
        EvidenceReplayService.ExportResult written = service.exportTo(request, output);
        Path contentPath = output.resolve(written.files().stream()
                .filter(value -> value.path().endsWith(".content"))
                .findFirst().orElseThrow().path());
        String exported = Files.readString(contentPath);
        assertFalse(exported.contains("super-secret"));
        assertFalse(exported.contains("private"));
        assertTrue(exported.contains("[REDACTED]"));
        assertEquals(3, service.exportAudits(ORG, fixture.runId).size());
    }

    @Test
    void replayMarksTamperedArtifactDigestAsGap() {
        Fixture fixture = fixture();
        byte[] original = "original".getBytes(StandardCharsets.UTF_8);
        ArtifactMetadata artifact = artifact(fixture.runId, "artifact-tamper-replay", original,
                "application/octet-stream");
        new ArtifactEvidenceApplicationService(fixture.database,
                metadata -> com.ouisani.aios.core.controlplane.integration
                        .FileArtifactContentVerifier.Verification.verifiedResult(),
                fixedClock()).createArtifact(artifact);

        EvidenceReplayService.ReplayResult result = new EvidenceReplayService(
                fixture.database, fixedClock(), metadata -> ArtifactContentReader.ReadResult.available(
                        "tampered".getBytes(StandardCharsets.UTF_8)))
                .replay(new EvidenceReplayService.ReplayRequest(ORG, fixture.runId));

        assertEquals(EvidenceReplayService.ReplayOutcome.FOUND, result.outcome());
        assertFalse(result.bundle().verification().artifactDigestsVerified());
        assertTrue(result.bundle().gaps().stream()
                .anyMatch(value -> value.code().equals("ARTIFACT_DIGEST_MISMATCH")));
    }

    private Fixture fixture() {
        Path root = tempDir.resolve("resource-root");
        try {
            Files.createDirectories(root);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("replay.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        ExecutorRegistry registry = new ExecutorRegistry(database, PUBLISHER, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, PUBLISHER, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Replay Org", OrganizationStatus.ACTIVE));
        organizations.createOrganization(new Organization(OTHER_ORG, "Other Org", OrganizationStatus.ACTIVE));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        ResourceSpace space = new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of(), null, "replay-retention");
        resources.createResourceSpace(space);
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                java.util.Set.of("read", "write"), java.util.Set.of(SPACE)));
        resources.bindPolicy(new com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding(
                BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, PUBLISHER, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "replay fixture", List.of("artifact"),
                List.of("metadata replayed")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-replay"), "fixture", "fixture", List.of()))));
        missions.confirmPlan(MISSION, 1);
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-replay")).value();
        assertNotNull(run);
        return new Fixture(database, run.runId());
    }

    private ArtifactMetadata artifact(StableId runId, String id, byte[] content, String mediaType) {
        return new ArtifactMetadata(new StableId(id), ORG, runId,
                new StableId("agent-replay"), new StableId("executor-replay"), mediaType,
                SchemaVersion.V1_0, "resource://space-replay/" + id,
                sha256(content), content.length, NOW, List.of(), SPACE, null);
    }

    private void appendTimeline(SqliteConnectionFactory database, StableId runId,
                                String eventId, String operation) {
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        long sequence = journal.nextSequence(ORG, runId);
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, NOW.plusSeconds(sequence),
                "trace-replay", new EventPayload.Data("replay.progress",
                Map.of("operation", operation)), ORG, null, null, null, SPACE, MISSION,
                runId, new StableId("node-replay"), POLICY);
        EvidenceRecord evidence = new EvidenceRecord(new StableId("evidence-" + eventId), ORG,
                runId, null, null, null, null, null, null, null, null,
                "REPLAY_TEST", "timeline fact", NOW);
        RunControlJournal.AppendResult result = new SqliteRunControlJournal(database)
                .append(event, evidence);
        assertTrue(result.accepted(), result.reasonCode());
    }

    private EventEnvelope event(String eventId, long sequence, String operation) {
        return new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, NOW.plusSeconds(sequence),
                "trace-replay", new EventPayload.Data("replay.progress",
                Map.of("operation", operation)), ORG, null, null, null, SPACE, MISSION,
                new StableId("run-replay"),
                new StableId("node-replay"), POLICY);
    }

    private Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private String sha256(byte[] value) {
        try {
            return "sha256:" + java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Fixture(SqliteConnectionFactory database, StableId runId) {
    }
}
