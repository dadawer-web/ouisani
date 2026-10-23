package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryIndexProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyPort;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.application.MemoryGovernanceService.MemoryWriteRequest;
import com.ouisani.aios.core.ipc.CallerContext;
import com.ouisani.aios.core.memory.MemoryLifecycleRuntime;
import com.ouisani.aios.core.memory.MemoryRecallHook;
import com.ouisani.aios.core.memory.VersionedMemoryStore;
import com.ouisani.aios.core.memory.providers.MemoryProvider;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.tool.DelegationGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3-07 precise migration proof for the old VersionedMemoryStore recall entry.
 * The runtime is given a throwing legacy provider so the test fails if the
 * migrated entry initializes or reads the old provider path.
 */
class LegacyVersionedMemoryStoreRecallGatewayTest {

    private static final Instant NOW = Instant.parse("2026-08-29T00:00:00Z");
    private static final StableId ORG = new StableId("org-vms-recall");
    private static final StableId OTHER_ORG = new StableId("org-vms-recall-other");
    private static final StableId SPACE = new StableId("space-vms-recall");
    private static final StableId POLICY = new StableId("policy-vms-recall");
    private static final StableId BINDING = new StableId("binding-vms-recall");
    private static final StableId MISSION = new StableId("mission-vms-recall");
    private static final StableId AGENT = new StableId("agent-vms-recall");
    private static final DomainEventPublisher PUBLISHER = event ->
            new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED,
                    event.envelope().eventId(), "vms-recall-fixture");

    @TempDir
    Path tempDir;

    @BeforeEach
    void resetRuntime() {
        MemoryLifecycleRuntime.shutdown();
        VersionedMemoryStore.setPrimaryStore(null);
        DelegationGuard.clear();
        CallerContext.clear();
    }

    @AfterEach
    void clearRuntimeAndIdentity() {
        MemoryLifecycleRuntime.shutdown();
        VersionedMemoryStore.setPrimaryStore(null);
        DelegationGuard.clear();
        CallerContext.clear();
    }

    @Test
    void runtimeRecallUsesCanonicalEvidenceBackedMetadataAndNeverLegacyProvider() {
        Fixture fixture = fixture();
        MemoryGovernanceService memory = governedMemory(fixture.database());
        EvidenceRepository evidence = new EvidenceRepository(fixture.database());
        MemoryRecord visible = propose(memory, fixture.runId(),
                new StableId("memory-vms-visible"), "verified canonical summary");
        MemoryRecord withoutEvidence = propose(memory, fixture.runId(),
                new StableId("memory-vms-gap"), "unverified summary");
        evidence.insert(evidenceFor(fixture.runId(), visible,
                new StableId("evidence-vms-visible")));

        VersionedMemoryStore.setPrimaryStore(new VersionedMemoryStore(new ThrowingLegacyProvider()));
        // setPrimaryStore is an existing compatibility hook that may create
        // the old lifecycle pipeline.  A clean composition unmounts that
        // transient wiring before mounting the canonical entry.
        MemoryLifecycleRuntime.shutdown();
        MemoryLifecycleRuntime.configureCanonicalRecallGateway(
                new LegacyVersionedMemoryStoreRecallGateway(memory, evidence));
        activateContext(fixture.runId());

        MemoryRecallHook.RecallResult result = MemoryLifecycleRuntime.recall(
                ORG.value(), fixture.runId().value(), null, AGENT.value(), "verified", "turn-vms");

        assertTrue(result.authorized());
        assertEquals(1, result.records().size());
        assertEquals("canonical:" + visible.memoryId().value(), result.records().get(0).key());
        assertTrue(result.context().contains("verified canonical summary"));
        assertFalse(result.context().contains(withoutEvidence.summary()));
        assertTrue(result.filteredCount() >= 1,
                "metadata without reverse Evidence must be filtered, not prompt eligible");
        assertNull(MemoryLifecycleRuntime.pipeline(),
                "canonical recall must not initialize the legacy VMS pipeline");
    }

    @Test
    void gatewayRequiresCurrentIdentityRunAndMemoryReadCapability() {
        Fixture fixture = fixture();
        MemoryGovernanceService memory = governedMemory(fixture.database());
        EvidenceRepository evidence = new EvidenceRepository(fixture.database());
        MemoryRecord record = propose(memory, fixture.runId(),
                new StableId("memory-vms-context"), "context-bound summary");
        evidence.insert(evidenceFor(fixture.runId(), record,
                new StableId("evidence-vms-context")));
        LegacyVersionedMemoryStoreRecallGateway gateway =
                new LegacyVersionedMemoryStoreRecallGateway(memory, evidence);

        MemoryRecallHook.RecallResult missingIdentity = gateway.recall(
                ORG.value(), fixture.runId().value(), null, AGENT.value(), "", null);
        assertFalse(missingIdentity.authorized());
        assertEquals("canonical_memory_context_required", missingIdentity.denialReason());

        activateContext(fixture.runId());
        MemoryRecallHook.RecallResult wrongOrganization = gateway.recall(
                OTHER_ORG.value(), fixture.runId().value(), null, AGENT.value(), "", null);
        MemoryRecallHook.RecallResult wrongRun = gateway.recall(
                ORG.value(), "run-vms-recall-unknown", null, AGENT.value(), "", null);
        assertFalse(wrongOrganization.authorized());
        assertFalse(wrongRun.authorized());
        assertEquals("canonical_memory_context_required", wrongOrganization.denialReason());
        assertEquals("canonical_memory_context_required", wrongRun.denialReason());
    }

    private MemoryRecord propose(MemoryGovernanceService memory, StableId runId,
                                 StableId memoryId, String summary) {
        MemoryGovernanceService.ProposalResult result = memory.propose(new MemoryWriteRequest(
                memoryId, ORG, MemoryScope.RUN, AGENT, runId,
                List.of(new StableId("source-" + memoryId.value())),
                "memory-ref://" + memoryId.value(), summary, "versioned-memory-store",
                AGENT, NOW, null, null, 1.0));
        assertEquals(MemoryGovernanceService.Outcome.CREATED, result.outcome());
        return result.record();
    }

    private EvidenceRecord evidenceFor(StableId runId, MemoryRecord record,
                                       StableId evidenceId) {
        return new EvidenceRecord(evidenceId, ORG, runId,
                null, null, null, null, null, null, null,
                record.memoryId(), "LEGACY_VMS_RECALL",
                "memoryId=" + record.memoryId().value(), NOW);
    }

    private void activateContext(StableId runId) {
        CallerContext.set(AGENT.value(), ORG.value());
        DelegationGuard.bindScope(DelegationGuard.createScope(runId.value()));
        DelegationGuard.activate(DelegationGuard.enter(
                "root-vms-recall", AGENT.value(), Set.of("memory:*"), null,
                60_000L, 10, null, ORG.value()));
    }

    private MemoryGovernanceService governedMemory(SqliteConnectionFactory database) {
        return new MemoryGovernanceService(database, new ReferenceMemoryContentProvider(),
                new NoopIndexProvider(), MemoryPolicyPort.denyAll(), fixedClock());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("vms-recall.sqlite3")));
        ExecutorRegistry registry = new ExecutorRegistry(database, PUBLISHER, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, PUBLISHER, fixedClock());
        organizations.createOrganization(new Organization(ORG, "VMS Recall Org",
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
                new PolicySetRef(POLICY, 1), "versioned memory recall fixture",
                List.of("memory-ref"), List.of("memory is scoped")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-vms-recall"), "memory", "memory", List.of()))));
        missions.confirmPlan(MISSION, 1);
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-vms-recall")).value();
        return new Fixture(database, run.runId());
    }

    private Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, StableId runId) {
    }

    private static final class NoopIndexProvider implements MemoryIndexProvider {
        @Override
        public String providerName() {
            return "noop-test-index";
        }

        @Override
        public void upsert(MemoryRecord record) {
        }

        @Override
        public void remove(MemoryRecord record) {
        }
    }

    private static final class ThrowingLegacyProvider implements MemoryProvider {
        @Override
        public boolean store(String agentId,
                             com.ouisani.aios.core.memory.providers.MemoryRecord record) {
            throw new AssertionError("legacy VersionedMemoryStore provider was touched");
        }

        @Override
        public String retrieve(String agentId, String query) {
            throw new AssertionError("legacy VersionedMemoryStore provider was touched");
        }

        @Override
        public void clear(String agentId) {
            throw new AssertionError("legacy VersionedMemoryStore provider was touched");
        }

        @Override
        public String providerName() {
            return "throwing-legacy-test-provider";
        }
    }
}
