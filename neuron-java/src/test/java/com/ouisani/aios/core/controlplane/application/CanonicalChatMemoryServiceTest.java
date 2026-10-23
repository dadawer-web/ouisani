package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryContentProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryIndexProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyPort;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression tests for the one migrated legacy Chat memory entry. */
class CanonicalChatMemoryServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-28T15:30:00Z");
    private static final StableId ORG = new StableId("org-chat-entry");
    private static final StableId OTHER_ORG = new StableId("org-chat-entry-other");
    private static final StableId SPACE = new StableId("space-chat-entry");
    private static final StableId POLICY = new StableId("policy-chat-entry");
    private static final StableId BINDING = new StableId("binding-chat-entry");
    private static final StableId MISSION = new StableId("mission-chat-entry");
    private static final StableId AGENT = new StableId("agent-chat-entry");
    private static final StableId PRINCIPAL = new StableId("principal-chat-entry");

    @TempDir
    Path tempDir;

    @Test
    void missingCanonicalContextDeniesWithoutCreatingMetadata() {
        Fixture fixture = fixture();

        CanonicalChatMemoryService.ReadResult read = fixture.chat.recall(
                new CanonicalChatMemoryService.Request(null, fixture.runA.runId().value(),
                        PRINCIPAL.value(), AGENT.value(), "turn-missing", "hello"));
        assertEquals(CanonicalChatMemoryService.Outcome.DENIED, read.outcome());
        assertEquals("CHAT_CANONICAL_CONTEXT_REQUIRED", read.code());
        assertTrue(read.memoryIds().isEmpty());

        CanonicalChatMemoryService.CaptureResult capture = fixture.chat.captureCompleted(
                new CanonicalChatMemoryService.Turn(
                        new CanonicalChatMemoryService.Request(
                                ORG.value(), fixture.runA.runId().value(), null,
                                AGENT.value(), "turn-missing", "hello"),
                        "hello", "answer"));
        assertEquals(CanonicalChatMemoryService.Outcome.DENIED, capture.outcome());
        assertEquals("CHAT_CANONICAL_CONTEXT_REQUIRED", capture.code());
        assertEquals(0, fixture.memory.metadataRepository().listCurrent(ORG, "chat").size());
        assertEquals(0, fixture.content.retainCalls,
                "a missing identity must not reach the content provider");
    }

    @Test
    void completedChatTurnUsesCanonicalMetadataEvidenceAndIsIdempotent() {
        Fixture fixture = fixture();
        CanonicalChatMemoryService.Request request = request(fixture.runA);
        String userText = "private chat payload must not be copied into metadata";
        String assistantText = "assistant answer with a secret payload";

        CanonicalChatMemoryService.CaptureResult first = fixture.chat.captureCompleted(
                new CanonicalChatMemoryService.Turn(request, userText, assistantText));
        assertEquals(CanonicalChatMemoryService.Outcome.CAPTURED, first.outcome());
        assertNotNull(first.record());
        assertNotNull(first.evidence());
        assertEquals(1, fixture.content.retainCalls);

        CanonicalChatMemoryService.CaptureResult duplicate = fixture.chat.captureCompleted(
                new CanonicalChatMemoryService.Turn(request, userText, assistantText));
        assertEquals(CanonicalChatMemoryService.Outcome.IDEMPOTENT, duplicate.outcome());
        assertEquals(first.record().memoryId(), duplicate.record().memoryId());
        assertEquals(first.evidence().evidenceId(), duplicate.evidence().evidenceId());
        assertEquals(1, fixture.content.retainCalls,
                "same turn must not retain a second body reference");

        assertEquals(1, fixture.evidence.evidenceRepository().findByMemoryRef(
                ORG, fixture.runA.runId(), first.record().memoryId()).size());
        assertTrue(first.evidence().summary().contains("principal=" + PRINCIPAL.value()));
        assertTrue(first.evidence().summary().contains("agentInstance=" + AGENT.value()));
        assertEquals(0, fixture.evidence.evidenceRepository().findByMemoryRef(
                OTHER_ORG, fixture.runA.runId(), first.record().memoryId()).size());

        CanonicalChatMemoryService.ReadResult read = fixture.chat.recall(request);
        assertEquals(CanonicalChatMemoryService.Outcome.ALLOWED, read.outcome());
        assertTrue(read.context().contains(first.record().memoryId().value()));
        assertFalse(read.context().contains(userText));
        assertFalse(read.context().contains(assistantText));
        assertTrue(read.context().contains("userDigest=sha256:"));
    }

    @Test
    void runAndOrganizationScopeCannotCrossReadCanonicalChatMemory() {
        Fixture fixture = fixture();
        CanonicalChatMemoryService.Request request = request(fixture.runA);
        CanonicalChatMemoryService.CaptureResult captured = fixture.chat.captureCompleted(
                new CanonicalChatMemoryService.Turn(request, "run A", "answer A"));
        assertEquals(CanonicalChatMemoryService.Outcome.CAPTURED, captured.outcome());

        CanonicalChatMemoryService.ReadResult otherRun = fixture.chat.recall(
                new CanonicalChatMemoryService.Request(ORG.value(), fixture.runB.runId().value(),
                        PRINCIPAL.value(), AGENT.value(), "turn-b", "hello"));
        assertEquals(CanonicalChatMemoryService.Outcome.ALLOWED, otherRun.outcome());
        assertTrue(otherRun.memoryIds().isEmpty(),
                "RUN-scoped Chat memory must not leak to a sibling Run");

        CanonicalChatMemoryService.ReadResult otherOrganization = fixture.chat.recall(
                new CanonicalChatMemoryService.Request(OTHER_ORG.value(), fixture.runA.runId().value(),
                        PRINCIPAL.value(), AGENT.value(), "turn-other-org", "hello"));
        assertEquals(CanonicalChatMemoryService.Outcome.DENIED, otherOrganization.outcome());
        assertEquals("CHAT_RUN_SCOPE_INVALID", otherOrganization.code());
    }

    @Test
    void failedTurnStoresOnlyBoundedDigestMetadataAndScopedEvidence() {
        Fixture fixture = fixture();
        CanonicalChatMemoryService.CaptureResult failed = fixture.chat.captureFailed(
                new CanonicalChatMemoryService.Turn(request(fixture.runA),
                        "user failure details", null), "provider timeout with secret=hidden");
        assertEquals(CanonicalChatMemoryService.Outcome.CAPTURED, failed.outcome());
        assertNotNull(failed.evidence());
        assertFalse(failed.record().summary().contains("user failure details"));
        assertFalse(failed.evidence().summary().contains("secret=hidden"));
        assertEquals(1, fixture.evidence.evidenceRepository().findByMemoryRef(
                ORG, fixture.runA.runId(), failed.record().memoryId()).size());
    }

    private CanonicalChatMemoryService.Request request(RunRecord run) {
        return new CanonicalChatMemoryService.Request(ORG.value(), run.runId().value(),
                PRINCIPAL.value(), AGENT.value(), "turn-chat-entry", "remember");
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("chat-entry.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Chat Entry Org",
                OrganizationStatus.ACTIVE));

        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path spaceRoot = tempDir.resolve("chat-space");
        try {
            Files.createDirectories(spaceRoot);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                spaceRoot.toString(), false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG,
                new PolicySetRef(POLICY, 1), null, null));

        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "capture chat memory", List.of(), List.of()));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("chat-node"), "chat", "capture", List.of()))));
        missions.confirmPlan(MISSION, 1);
        RunRecord runA = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "chat-run-a")).value();
        RunRecord runB = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "chat-run-b")).value();

        RecordingContent content = new RecordingContent();
        MemoryGovernanceService memory = new MemoryGovernanceService(database, content,
                new RecordingIndex(), MemoryPolicyPort.denyAll(), fixedClock());
        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(database);
        return new Fixture(database, runA, runB, content, memory, evidence,
                new CanonicalChatMemoryService(memory, evidence, fixedClock()));
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, RunRecord runA, RunRecord runB,
                           RecordingContent content, MemoryGovernanceService memory,
                           ArtifactEvidenceApplicationService evidence,
                           CanonicalChatMemoryService chat) {
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "test");
        }
    }

    private static final class RecordingContent implements MemoryContentProvider {
        private int retainCalls;

        @Override
        public String providerName() {
            return "chat-test-content";
        }

        @Override
        public void retain(String contentRef) {
            retainCalls++;
        }

        @Override
        public void tombstone(String contentRef) {
        }
    }

    private static final class RecordingIndex implements MemoryIndexProvider {
        @Override
        public String providerName() {
            return "chat-test-index";
        }

        @Override
        public void upsert(com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord record) {
        }

        @Override
        public void remove(com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord record) {
        }
    }
}
