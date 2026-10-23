package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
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
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.ipc.CallerContext;
import com.ouisani.aios.core.memory.MemoryManager;
import com.ouisani.aios.core.memory.VersionedMemoryStore;
import com.ouisani.aios.core.memory.providers.TokenZramProvider;
import com.ouisani.aios.core.memory.providers.MemoryProvider;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.syscall.SyscallResponse;
import com.ouisani.aios.core.syscall.schema.MemoryPayload;
import com.ouisani.aios.core.tool.DelegationGuard;
import com.ouisani.aios.core.network.MemoryViewerRoutes;
import com.ouisani.aios.core.TaskScheduler;
import com.ouisani.aios.user.bin.AiosAppManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-07 precise migration proof for MemoryManager's agent-scoped syscall entry. */
class LegacyMemoryCanonicalGatewayTest {

    private static final Instant NOW = Instant.parse("2026-08-28T08:00:00Z");
    private static final StableId ORG = new StableId("org-legacy-memory");
    private static final StableId OTHER_ORG = new StableId("org-legacy-memory-other");
    private static final StableId SPACE = new StableId("space-legacy-memory");
    private static final StableId POLICY = new StableId("policy-legacy-memory");
    private static final StableId BINDING = new StableId("binding-legacy-memory");
    private static final StableId MISSION = new StableId("mission-legacy-memory");
    private static final StableId AGENT = new StableId("agent-legacy-memory");
    private static final DomainEventPublisher PUBLISHER = event ->
            new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "fixture");

    @TempDir
    Path tempDir;

    @AfterEach
    void clearProcessContexts() {
        MemoryManager.getInstance().clearCanonicalGateway();
        DelegationGuard.clear();
        com.ouisani.aios.core.ipc.CallerContext.clear();
    }

    @Test
    void exactMemoryManagerEntryUsesCanonicalMetadataAndEvidenceSourceReverseLookup() {
        Fixture fixture = fixture();
        RecordingBody body = new RecordingBody();
        EvidenceRepository evidence = new EvidenceRepository(fixture.database);
        MemoryGovernanceService memory = governedMemory(fixture.database);
        LegacyMemoryCanonicalGateway gateway = new LegacyMemoryCanonicalGateway(
                memory, body, evidence, fixedClock());
        MemoryManager manager = MemoryManager.getInstance();
        manager.configureCanonicalGateway(gateway);

        SyscallResponse missingContext = manager.processMemorySyscall(AGENT.value(),
                new MemoryPayload("store", null, "private legacy content"));
        assertFalse(missingContext.success());
        assertEquals("MEMORY_CANONICAL_CONTEXT_REQUIRED", missingContext.errorMessage());
        assertEquals(0, body.storeCalls,
                "missing canonical identity must not touch the old body provider");

        activateContext(fixture.runId());
        SyscallResponse stored = manager.processMemorySyscall(AGENT.value(),
                new MemoryPayload("store", null, "private legacy content"));
        assertTrue(stored.success(), stored.toString());
        assertTrue(stored.data().contains("memoryId=legacy-memory-"));
        assertFalse(stored.data().contains("private legacy content"));

        String memoryId = field(stored.data(), "memoryId");
        MemoryRecord canonicalRecord = memory.metadataRepository()
                .findCurrent(ORG, new StableId(memoryId)).orElseThrow();
        assertEquals(fixture.runId(), canonicalRecord.subjectId());
        assertEquals(AGENT, canonicalRecord.createdByAgentInstanceId());
        assertEquals(1, canonicalRecord.sourceRefs().size());
        assertEquals("legacy-memory-manager", canonicalRecord.classification());

        List<EvidenceRecord> reverse = evidence.findByMemoryRef(ORG, fixture.runId(),
                canonicalRecord.memoryId());
        assertEquals(1, reverse.size());
        assertEquals(canonicalRecord.memoryId(), reverse.get(0).memoryRefId());
        assertTrue(reverse.get(0).summary().contains(
                "sourceRef=" + canonicalRecord.sourceRefs().get(0).value()));
        assertEquals(0, evidence.findByMemoryRef(OTHER_ORG, fixture.runId(),
                canonicalRecord.memoryId()).size());
    }

    @Test
    void retrieveRequiresCanonicalVisibleRecordAndDeleteCannotClearLegacyNamespace() {
        Fixture fixture = fixture();
        RecordingBody body = new RecordingBody();
        LegacyMemoryCanonicalGateway gateway = new LegacyMemoryCanonicalGateway(
                governedMemory(fixture.database), body, new EvidenceRepository(fixture.database),
                fixedClock());

        LegacyMemoryCanonicalGateway.RequestContext context = new LegacyMemoryCanonicalGateway.RequestContext(
                ORG, fixture.runId(), AGENT, AGENT);
        SyscallResponse beforeStore = gateway.execute(AGENT.value(),
                new MemoryPayload("retrieve", "content", null), context);
        assertTrue(beforeStore.success());
        assertEquals("", beforeStore.data());
        assertEquals(0, body.retrieveCalls,
                "unproven canonical metadata must prevent body reads");

        SyscallResponse stored = gateway.execute(AGENT.value(),
                new MemoryPayload("store", null, "canonical readable content"), context);
        assertTrue(stored.success(), stored.toString());
        SyscallResponse retrieved = gateway.execute(AGENT.value(),
                new MemoryPayload("retrieve", "readable", null), context);
        assertTrue(retrieved.success());
        assertEquals("canonical readable content", retrieved.data());
        assertEquals(1, body.retrieveCalls);

        SyscallResponse deleted = gateway.execute(AGENT.value(),
                new MemoryPayload("delete", "anything", null), context);
        assertFalse(deleted.success());
        assertEquals("MEMORY_DELETE_REQUIRES_CANONICAL_MEMORY_ID", deleted.errorMessage());
        assertEquals(0, body.removeCalls,
                "legacy namespace clear must not be reachable through the mounted gateway");
    }

    @Test
    void unscopedMemoryManagerEntryUsesCurrentCanonicalContextAndNeverDefaultNamespace() {
        Fixture fixture = fixture();
        RecordingBody body = new RecordingBody();
        EvidenceRepository evidence = new EvidenceRepository(fixture.database);
        MemoryGovernanceService memory = governedMemory(fixture.database);
        MemoryManager manager = MemoryManager.getInstance();
        manager.configureCanonicalGateway(new LegacyMemoryCanonicalGateway(
                memory, body, evidence, fixedClock()));

        SyscallResponse missingContext = manager.processMemorySyscall(
                new MemoryPayload("store", null, "unscoped requires identity"));
        assertFalse(missingContext.success());
        assertEquals("MEMORY_CANONICAL_CONTEXT_REQUIRED", missingContext.errorMessage());
        assertEquals(0, body.storeCalls);

        CallerContext.set(AGENT.value(), ORG.value());
        SyscallResponse missingRun = manager.processMemorySyscall(
                new MemoryPayload("store", null, "missing run must be denied"));
        assertFalse(missingRun.success());
        assertEquals("MEMORY_CANONICAL_CONTEXT_REQUIRED", missingRun.errorMessage());
        assertEquals(0, body.storeCalls);
        CallerContext.clear();

        activateContext(fixture.runId());
        SyscallResponse stored = manager.processMemorySyscall(
                new MemoryPayload("store", null, "unscoped canonical value"));
        assertTrue(stored.success(), stored.toString());
        String memoryId = field(stored.data(), "memoryId");
        MemoryRecord record = memory.metadataRepository()
                .findCurrent(ORG, new StableId(memoryId)).orElseThrow();
        assertEquals(fixture.runId(), record.subjectId());
        assertEquals(1, evidence.findByMemoryRef(ORG, fixture.runId(), record.memoryId()).size());

        SyscallResponse delete = manager.processMemorySyscall(
                new MemoryPayload("delete", "ignored", null));
        assertFalse(delete.success());
        assertEquals("MEMORY_DELETE_REQUIRES_CANONICAL_MEMORY_ID", delete.errorMessage());
        assertEquals(0, body.removeCalls,
                "the no-agent overload must not regain the old default namespace clear");
    }

    @Test
    void crossOrganizationOrUnknownRunIsRejectedBeforeLegacyProvider() {
        Fixture fixture = fixture();
        RecordingBody body = new RecordingBody();
        LegacyMemoryCanonicalGateway gateway = new LegacyMemoryCanonicalGateway(
                governedMemory(fixture.database), body, new EvidenceRepository(fixture.database),
                fixedClock());

        LegacyMemoryCanonicalGateway.RequestContext wrongOrganization =
                new LegacyMemoryCanonicalGateway.RequestContext(OTHER_ORG, fixture.runId(), AGENT, AGENT);
        SyscallResponse crossOrganization = gateway.execute(AGENT.value(),
                new MemoryPayload("store", null, "must not cross organization"), wrongOrganization);
        assertFalse(crossOrganization.success());
        assertEquals("MEMORY_RUN_SCOPE_INVALID", crossOrganization.errorMessage());

        LegacyMemoryCanonicalGateway.RequestContext unknownRun =
                new LegacyMemoryCanonicalGateway.RequestContext(ORG,
                        new StableId("run-legacy-memory-unknown"), AGENT, AGENT);
        SyscallResponse unknown = gateway.execute(AGENT.value(),
                new MemoryPayload("store", null, "must not write unknown run"), unknownRun);
        assertFalse(unknown.success());
        assertEquals("MEMORY_RUN_SCOPE_INVALID", unknown.errorMessage());
        assertEquals(0, body.storeCalls);
    }

    @Test
    void repeatedStoreIsIdempotentInCanonicalMetadataAndEvidence() {
        Fixture fixture = fixture();
        RecordingBody body = new RecordingBody();
        EvidenceRepository evidence = new EvidenceRepository(fixture.database);
        MemoryGovernanceService memory = governedMemory(fixture.database);
        LegacyMemoryCanonicalGateway gateway = new LegacyMemoryCanonicalGateway(
                memory, body, evidence, fixedClock());
        LegacyMemoryCanonicalGateway.RequestContext context = new LegacyMemoryCanonicalGateway.RequestContext(
                ORG, fixture.runId(), AGENT, AGENT);

        SyscallResponse first = gateway.execute(AGENT.value(),
                new MemoryPayload("store", null, "same canonical value"), context);
        SyscallResponse second = gateway.execute(AGENT.value(),
                new MemoryPayload("store", null, "same canonical value"), context);

        assertTrue(first.success(), first.toString());
        assertTrue(second.success(), second.toString());
        String memoryId = field(first.data(), "memoryId");
        assertEquals(memoryId, field(second.data(), "memoryId"));
        assertEquals(1, memory.metadataRepository()
                .history(ORG, new StableId(memoryId)).size());
        assertEquals(1, evidence.findByMemoryRef(ORG, fixture.runId(), new StableId(memoryId)).size());
    }

    @Test
    void appManagerBootstrapCannotReinstallUnscopedPrimaryAfterCanonicalMount() {
        Fixture fixture = fixture();
        RecordingBody body = new RecordingBody();
        EvidenceRepository evidence = new EvidenceRepository(fixture.database);
        MemoryGovernanceService memory = governedMemory(fixture.database);
        LegacyMemoryCanonicalGateway gateway = new LegacyMemoryCanonicalGateway(
                memory, body, evidence, fixedClock());
        MemoryManager manager = MemoryManager.getInstance();
        VersionedMemoryStore savedPrimary = VersionedMemoryStore.getPrimaryStore();
        try {
            VersionedMemoryStore.setPrimaryStore(new VersionedMemoryStore(new TokenZramProvider()));
            manager.configureCanonicalGateway(gateway);

            // SyscallServer mounts after the legacy shell bootstrap; mounting
            // must retire the stale projection, and a later configure call
            // must not recreate it without a canonical scope.
            assertTrue(manager.isCanonicalGatewayMounted());
            assertNull(VersionedMemoryStore.getPrimaryStore());
            AiosAppManager.configure(new TaskScheduler());
            assertNull(VersionedMemoryStore.getPrimaryStore());
            assertEquals(503, MemoryViewerRoutes.handleList(
                    VersionedMemoryStore::getPrimaryStore, AGENT.value()).status());

            activateContext(fixture.runId());
            SyscallResponse stored = manager.processMemorySyscall(AGENT.value(),
                    new MemoryPayload("store", null, "app manager canonical evidence"));
            assertTrue(stored.success(), stored.toString());
            StableId memoryId = new StableId(field(stored.data(), "memoryId"));
            assertEquals(1, evidence.findByMemoryRef(ORG, fixture.runId(), memoryId).size());
            assertEquals(0, evidence.findByMemoryRef(OTHER_ORG, fixture.runId(), memoryId).size());
        } finally {
            manager.clearCanonicalGateway(gateway);
            VersionedMemoryStore.setPrimaryStore(savedPrimary);
        }
    }

    private void activateContext(StableId runId) {
        DelegationGuard.bindScope(DelegationGuard.createScope(runId.value()));
        DelegationGuard.activate(DelegationGuard.enter(
                "root-legacy-memory", AGENT.value(), Set.of("memory:*"), null,
                60_000L, 10, null, ORG.value()));
    }

    private MemoryGovernanceService governedMemory(SqliteConnectionFactory database) {
        return new MemoryGovernanceService(database, new ReferenceMemoryContentProvider(),
                new UnavailableMemoryIndexProvider(),
                com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyPort.denyAll(),
                fixedClock());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("legacy-memory.sqlite3")));
        ExecutorRegistry registry = new ExecutorRegistry(database, PUBLISHER, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, PUBLISHER, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Legacy Memory Org",
                OrganizationStatus.ACTIVE));
        organizations.createOrganization(new Organization(OTHER_ORG, "Other Org",
                OrganizationStatus.ACTIVE));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                tempDir.toString(), false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read", "write"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG,
                new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, PUBLISHER, fixedClock());
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "legacy memory fixture",
                List.of("memory-ref"), List.of("memory is scoped")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-legacy-memory"), "memory", "memory", List.of()))));
        missions.confirmPlan(MISSION, 1);
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-legacy-memory")).value();
        return new Fixture(database, run.runId());
    }

    private Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static String field(String data, String name) {
        return List.of(data.split(";"))
                .stream()
                .filter(value -> value.startsWith(name + "="))
                .findFirst()
                .orElseThrow()
                .substring(name.length() + 1);
    }

    private record Fixture(SqliteConnectionFactory database, StableId runId) {
    }

    private static final class RecordingBody implements LegacyMemoryCanonicalGateway.LegacyMemoryBodyPort {
        private final Map<String, String> values = new HashMap<>();
        private int storeCalls;
        private int retrieveCalls;
        private int removeCalls;

        @Override
        public boolean store(String namespace, String key, String content, Instant createdAt) {
            storeCalls++;
            values.put(namespace + "\u0000" + key, content);
            return true;
        }

        @Override
        public String retrieve(String namespace, String query) {
            retrieveCalls++;
            return values.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(namespace + "\u0000"))
                    .map(Map.Entry::getValue)
                    .filter(value -> value.contains(query))
                    .findFirst().orElse("");
        }

        @Override
        public boolean remove(String namespace, String key) {
            removeCalls++;
            return values.remove(namespace + "\u0000" + key) != null;
        }
    }
}
