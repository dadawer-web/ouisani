package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryAccessContext;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryContentProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryIndexProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyDecision;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyPort;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryStatus;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-07 durable scope, lifecycle, conflict, provenance and tombstone gates. */
class MemoryGovernanceServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-28T08:00:00Z");
    private static final StableId ORG = new StableId("org-memory");
    private static final StableId OTHER_ORG = new StableId("org-other");
    private static final StableId AGENT = new StableId("agent-memory");
    private static final StableId OTHER_AGENT = new StableId("agent-other");
    private static final StableId SOURCE = new StableId("artifact-source-1");

    @TempDir
    Path temp;

    @Test
    void privateMemoryIsDurableOwnerOnlyAndNeverCrossOrganization() {
        Path databasePath = temp.resolve("memory.sqlite");
        RecordingIndex index = new RecordingIndex();
        MemoryGovernanceService service = service(databasePath, allowPolicy(), index, new RecordingContent());

        MemoryGovernanceService.ProposalResult proposal = service.propose(request(
                new StableId("memory-private"), ORG, MemoryScope.PRIVATE, AGENT,
                null, "content://private/1", "chat preference"));
        assertEquals(MemoryGovernanceService.Outcome.CREATED, proposal.outcome());
        assertEquals(MemoryStatus.CANDIDATE, proposal.record().status());
        assertEquals(List.of(SOURCE), proposal.record().sourceRefs());
        assertEquals(1, index.upserts.get());

        MemoryAccessContext owner = access(ORG, AGENT);
        assertEquals(MemoryGovernanceService.Outcome.OK,
                service.read(owner, proposal.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.DENIED,
                service.read(access(ORG, OTHER_AGENT), proposal.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.SCOPE_DENIED,
                service.read(access(OTHER_ORG, AGENT), proposal.record().memoryId()).outcome());

        // A new service instance reconstructs the current version from SQLite, not an in-memory map.
        MemoryGovernanceService restarted = service(databasePath, allowPolicy(), new RecordingIndex(),
                new RecordingContent());
        MemoryGovernanceService.ReadResult restored = restarted.read(owner, proposal.record().memoryId());
        assertEquals(MemoryGovernanceService.Outcome.OK, restored.outcome());
        assertEquals(proposal.record(), restored.record());
    }

    @Test
    void promotionRequiresPolicyAndWritesAuditableDecision() {
        Path databasePath = temp.resolve("promotion.sqlite");
        RecordingContent content = new RecordingContent();
        RecordingIndex index = new RecordingIndex();
        MemoryGovernanceService denied = service(databasePath, MemoryPolicyPort.denyAll(), index, content);
        MemoryGovernanceService.ProposalResult proposal = denied.propose(request(
                new StableId("memory-promotion"), ORG, MemoryScope.PRIVATE, AGENT,
                null, "content://promotion/1", "promote me"));

        MemoryGovernanceService.PromotionResult blocked = denied.promote(access(ORG, AGENT),
                proposal.record().memoryId(), 1, MemoryScope.ORGANIZATION, null);
        assertEquals(MemoryGovernanceService.Outcome.DENIED, blocked.outcome());
        assertNull(blocked.record());
        assertTrue(denied.auditTrail(ORG, proposal.record().memoryId()).stream()
                .anyMatch(audit -> audit.eventType().equals("PROMOTION_DENIED")));

        MemoryGovernanceService allowed = service(databasePath, allowPolicy(), index, content);
        MemoryGovernanceService.PromotionResult promoted = allowed.promote(access(ORG, AGENT),
                proposal.record().memoryId(), 1, MemoryScope.ORGANIZATION, null);
        assertEquals(MemoryGovernanceService.Outcome.CREATED, promoted.outcome());
        assertEquals(MemoryScope.ORGANIZATION, promoted.record().scope());
        assertEquals(MemoryStatus.ACTIVE, promoted.record().status());
        assertEquals(2, allowed.metadataRepository().history(ORG, proposal.record().memoryId()).size());
    }

    @Test
    void conflictingSourceIsPreservedAndCreatesResolutionTask() {
        Path databasePath = temp.resolve("conflict.sqlite");
        MemoryGovernanceService service = service(databasePath, allowPolicy(),
                new RecordingIndex(), new RecordingContent());
        StableId memoryId = new StableId("memory-conflict");
        MemoryGovernanceService.ProposalResult first = service.propose(request(
                memoryId, ORG, MemoryScope.PRIVATE, AGENT, null,
                "content://conflict/a", "source A"));
        MemoryGovernanceService.ProposalResult second = service.propose(request(
                memoryId, ORG, MemoryScope.PRIVATE, AGENT, null,
                "content://conflict/b", "source B"));

        assertEquals(MemoryGovernanceService.Outcome.CONFLICT, second.outcome());
        assertNotNull(second.resolutionTask());
        assertEquals(1, second.resolutionTask().leftVersion());
        assertEquals(2, second.resolutionTask().rightVersion());
        List<MemoryRecord> history = service.metadataRepository().history(ORG, memoryId);
        assertEquals(2, history.size());
        assertEquals(MemoryStatus.CONFLICTED, history.get(0).status());
        assertEquals(MemoryStatus.CONFLICTED, history.get(1).status());
        assertEquals(1, service.openResolutionTasks(ORG).size());
        assertEquals("content://conflict/a", history.get(0).contentRef());
        assertEquals("content://conflict/b", history.get(1).contentRef());
        assertEquals(first.record().sourceRefs(), history.get(0).sourceRefs());
    }

    @Test
    void conflictResolutionIsExplicitAndKeepsBothSourceVersionsAuditable() {
        Path databasePath = temp.resolve("conflict-resolution.sqlite");
        MemoryGovernanceService service = service(databasePath, allowPolicy(),
                new RecordingIndex(), new RecordingContent());
        StableId memoryId = new StableId("memory-conflict-resolved");
        service.propose(request(memoryId, ORG, MemoryScope.PRIVATE, AGENT, null,
                "content://conflict-resolved/a", "source A"));
        MemoryGovernanceService.ProposalResult conflict = service.propose(request(
                memoryId, ORG, MemoryScope.PRIVATE, AGENT, null,
                "content://conflict-resolved/b", "source B"));

        MemoryGovernanceService.ResolutionResult resolved = service.resolve(
                access(ORG, AGENT), conflict.resolutionTask().taskId(), 1);

        assertEquals(MemoryGovernanceService.Outcome.CREATED, resolved.outcome());
        assertEquals(3, resolved.record().version());
        assertEquals(MemoryStatus.ACTIVE, resolved.record().status());
        List<MemoryRecord> history = service.metadataRepository().history(ORG, memoryId);
        assertEquals(List.of(MemoryStatus.SUPERSEDED, MemoryStatus.SUPERSEDED,
                MemoryStatus.ACTIVE), history.stream().map(MemoryRecord::status).toList());
        assertEquals(0, service.openResolutionTasks(ORG).size());
        assertTrue(service.auditTrail(ORG, memoryId).stream()
                .anyMatch(audit -> audit.eventType().equals("CONFLICT_RESOLVED")));
    }

    @Test
    void roleRunAndExplicitGrantReadsStayWithinOrganizationScope() {
        Path databasePath = temp.resolve("scope-variants.sqlite");
        MemoryGovernanceService service = service(databasePath, allowPolicy(),
                new RecordingIndex(), new RecordingContent());
        MemoryGovernanceService.ProposalResult role = service.propose(request(
                new StableId("memory-role"), ORG, MemoryScope.ROLE, AGENT,
                new StableId("role-reviewer"), "content://role/1", "role memory"));
        MemoryGovernanceService.ProposalResult run = service.propose(request(
                new StableId("memory-run"), ORG, MemoryScope.RUN, AGENT,
                new StableId("run-a"), "content://run/1", "run memory"));

        assertEquals(MemoryGovernanceService.Outcome.DENIED,
                service.read(access(ORG, AGENT), role.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.OK,
                service.read(new MemoryAccessContext(ORG, AGENT,
                        Set.of(new StableId("role-reviewer")), Set.of(), Set.of()),
                        role.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.DENIED,
                service.read(new MemoryAccessContext(ORG, AGENT, Set.of(), Set.of(), Set.of()),
                        run.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.OK,
                service.read(new MemoryAccessContext(ORG, AGENT, Set.of(),
                        Set.of(new StableId("run-a")), Set.of()), run.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.OK,
                service.read(new MemoryAccessContext(ORG, OTHER_AGENT, Set.of(), Set.of(),
                        Set.of(role.record().memoryId())), role.record().memoryId()).outcome());
        assertEquals(MemoryGovernanceService.Outcome.SCOPE_DENIED,
                service.read(new MemoryAccessContext(OTHER_ORG, AGENT,
                        Set.of(new StableId("role-reviewer")), Set.of(),
                        Set.of(role.record().memoryId())), role.record().memoryId()).outcome());
    }

    @Test
    void expiredCandidateIsDurablyHidden() {
        Path databasePath = temp.resolve("expiry.sqlite");
        Clock beforeExpiry = Clock.fixed(NOW, ZoneOffset.UTC);
        MemoryGovernanceService service = new MemoryGovernanceService(
                new MemoryMetadataRepository(factory(databasePath)), new RecordingContent(),
                new RecordingIndex(), allowPolicy(), beforeExpiry);
        MemoryGovernanceService.ProposalResult proposal = service.propose(new MemoryGovernanceService.MemoryWriteRequest(
                new StableId("memory-expiring"), ORG, MemoryScope.PRIVATE, AGENT, null,
                List.of(SOURCE), "content://expiry/1", "expires", "chat", AGENT,
                NOW, NOW.plusSeconds(30), null, 0.7));
        assertEquals(MemoryGovernanceService.Outcome.CREATED, proposal.outcome());

        MemoryGovernanceService afterExpiry = new MemoryGovernanceService(
                new MemoryMetadataRepository(factory(databasePath)), new RecordingContent(),
                new RecordingIndex(), allowPolicy(), Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC));
        assertEquals(1, afterExpiry.expire(ORG));
        assertEquals(MemoryGovernanceService.Outcome.NOT_FOUND,
                afterExpiry.read(access(ORG, AGENT), proposal.record().memoryId()).outcome());
        assertEquals(MemoryStatus.EXPIRED,
                afterExpiry.metadataRepository().findCurrent(ORG, proposal.record().memoryId()).orElseThrow().status());
    }

    @Test
    void indexDeleteFailureLeavesTombstonePendingAndNeverClaimsComplete() {
        Path databasePath = temp.resolve("tombstone.sqlite");
        FailingIndex index = new FailingIndex();
        MemoryGovernanceService service = service(databasePath, allowPolicy(), index, new RecordingContent());
        MemoryGovernanceService.ProposalResult proposal = service.propose(request(
                new StableId("memory-delete"), ORG, MemoryScope.PRIVATE, AGENT,
                null, "content://delete/1", "delete me"));
        MemoryGovernanceService.DeleteResult deletion = service.delete(access(ORG, AGENT),
                proposal.record().memoryId());
        assertEquals(MemoryGovernanceService.Outcome.PARTIAL, deletion.outcome());
        assertEquals("MEMORY_INDEX_DELETE_FAILED", deletion.code());
        assertEquals(MemoryStatus.TOMBSTONE_INDEX_PENDING,
                service.metadataRepository().findCurrent(ORG, proposal.record().memoryId()).orElseThrow().status());
        assertEquals(MemoryGovernanceService.Outcome.NOT_FOUND,
                service.read(access(ORG, AGENT), proposal.record().memoryId()).outcome());
        assertTrue(service.auditTrail(ORG, proposal.record().memoryId()).stream()
                .anyMatch(audit -> audit.eventType().equals("TOMBSTONE_INCOMPLETE")));
    }

    @Test
    void indexWriteFailureIsVisibleAfterDurableMetadataCommit() {
        Path databasePath = temp.resolve("index-write-failure.sqlite");
        MemoryGovernanceService service = service(databasePath, allowPolicy(),
                new FailingUpsertIndex(), new RecordingContent());

        MemoryGovernanceService.ProposalResult proposal = service.propose(request(
                new StableId("memory-index-failure"), ORG, MemoryScope.PRIVATE, AGENT,
                null, "content://index-failure/1", "index failure"));

        assertEquals(MemoryGovernanceService.Outcome.CREATED, proposal.outcome());
        assertEquals("MEMORY_INDEX_WRITE_FAILED", proposal.code());
        assertEquals(MemoryStatus.CANDIDATE,
                service.metadataRepository().findCurrent(ORG, proposal.record().memoryId())
                        .orElseThrow().status());
        assertEquals("FAILED", service.metadataRepository().indexState(
                ORG, proposal.record().memoryId(), proposal.record().version()));
        assertEquals("test-content", service.contentProviderName());
        assertEquals("test-index", service.indexProviderName());
    }

    private MemoryGovernanceService service(Path path, MemoryPolicyPort policy,
                                             MemoryIndexProvider index,
                                             MemoryContentProvider content) {
        return new MemoryGovernanceService(factory(path), content, index, policy,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private SqliteConnectionFactory factory(Path path) {
        return new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(path));
    }

    private static MemoryGovernanceService.MemoryWriteRequest request(
            StableId memoryId, StableId organizationId, MemoryScope scope, StableId owner,
            StableId subject, String contentRef, String summary) {
        return new MemoryGovernanceService.MemoryWriteRequest(memoryId, organizationId, scope,
                owner, subject, List.of(SOURCE), contentRef, summary, "chat", AGENT,
                NOW, null, null, 0.8);
    }

    private static MemoryAccessContext access(StableId organizationId, StableId principal) {
        return new MemoryAccessContext(organizationId, principal, Set.of(), Set.of(), Set.of());
    }

    private static MemoryPolicyPort allowPolicy() {
        return new MemoryPolicyPort() {
            @Override
            public MemoryPolicyDecision authorizePromotion(MemoryRecord candidate,
                                                           MemoryScope targetScope,
                                                           StableId actorId, Instant now) {
                return new MemoryPolicyDecision(new StableId("decision-memory-promote"), true,
                        "MEMORY_PROMOTION_POLICY_ALLOWED", actorId, now);
            }

            @Override
            public MemoryPolicyDecision authorizeDelete(MemoryRecord record, StableId actorId,
                                                        Instant now) {
                return new MemoryPolicyDecision(new StableId("decision-memory-delete"), true,
                        "MEMORY_DELETE_POLICY_ALLOWED", actorId, now);
            }
        };
    }

    private static class RecordingContent implements MemoryContentProvider {
        final List<String> retained = new ArrayList<>();
        final List<String> tombstoned = new ArrayList<>();

        @Override
        public String providerName() {
            return "test-content";
        }

        @Override
        public void retain(String contentRef) {
            retained.add(contentRef);
        }

        @Override
        public void tombstone(String contentRef) {
            tombstoned.add(contentRef);
        }
    }

    private static class RecordingIndex implements MemoryIndexProvider {
        final AtomicInteger upserts = new AtomicInteger();

        @Override
        public String providerName() {
            return "test-index";
        }

        @Override
        public void upsert(MemoryRecord record) {
            upserts.incrementAndGet();
        }

        @Override
        public void remove(MemoryRecord record) {
        }
    }

    private static final class FailingIndex extends RecordingIndex {
        @Override
        public void remove(MemoryRecord record) {
            throw new IllegalStateException("index unavailable");
        }
    }

    private static final class FailingUpsertIndex extends RecordingIndex {
        @Override
        public void upsert(MemoryRecord record) {
            throw new IllegalStateException("index unavailable");
        }
    }
}
