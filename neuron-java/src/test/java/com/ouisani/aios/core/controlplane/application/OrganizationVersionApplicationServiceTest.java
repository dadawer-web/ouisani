package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersionStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OrganizationVersionApplicationServiceTest {

    private static final StableId ORG = new StableId("org-p2-01");
    private static final StableId ROLE = new StableId("role-p2-01");
    private static final StableId PROFILE = new StableId("profile-p2-01");
    private static final StableId EXECUTOR = new StableId("executor-p2-01");
    private static final StableId CAPABILITY = new StableId("cap-p2-01");
    private static final StableId SPACE = new StableId("space-p2-01");
    private static final StableId POLICY = new StableId("policy-p2-01");
    private static final StableId BINDING = new StableId("binding-p2-01");
    private static final StableId MISSION = new StableId("mission-p2-01");
    private static final Instant NOW = Instant.parse("2026-02-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void legacyOrganizationGetsPublishedVersionAndNewRunBindsIt() throws Exception {
        Fixture fixture = fixture();
        OrganizationVersionApplicationService versions = fixture.versions();

        OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> ensured =
                versions.ensurePublishedVersion(ORG);
        assertEquals(OrganizationVersionApplicationService.Outcome.IDEMPOTENT, ensured.outcome(),
                "v11 startup migration must already have imported the P1 rows");
        assertEquals(OrganizationVersionStatus.PUBLISHED, ensured.value().status());
        assertEquals(1, ensured.value().revision());
        assertEquals("legacy-p1-migration", ensured.value().createdBy());
        OrganizationApplicationService.ServiceResult<?> legacyWrite = fixture.organizations()
                .updateRole(new RoleDefinition(ROLE, ORG, "legacy mutation", "must be blocked",
                        List.of(requirement())), 0);
        assertEquals(OrganizationApplicationService.Outcome.REJECTED, legacyWrite.outcome());
        assertEquals("ORGANIZATION_VERSION_IMMUTABLE", legacyWrite.error().code());

        fixture.missions.createMission(new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "versioned mission", List.of("result.json"),
                List.of("version fixed")));
        fixture.missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(new StableId("node-p2-01"), "reader", "read", List.of()))));
        fixture.missions.confirmPlan(MISSION, 1);
        RunRecord run = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-p2-01")).value();
        assertEquals(ensured.value().organizationVersionId(), run.organizationVersionId());
        assertEquals(run.organizationVersionId(), fixture.missions.findRun(run.runId()).orElseThrow()
                .organizationVersionId());

        OrganizationVersion draft = versions.createDraft(ORG, "owner-p2-01").value();
        OrganizationVersion changed = draft.withSnapshot(
                List.of(new RoleDefinition(ROLE, ORG, "Reader after run", "updated", List.of(requirement()))),
                draft.profiles(), draft.assignments());
        OrganizationVersion updated = versions.updateDraft(changed, draft.version()).value();
        OrganizationVersion published = versions.publish(updated.organizationVersionId(), updated.version()).value();
        RunRecord laterRun = fixture.missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "start-p2-01-after-publish")).value();
        assertEquals(run.organizationVersionId(), fixture.missions.findRun(run.runId()).orElseThrow()
                .organizationVersionId(), "existing Run must retain its historical version");
        assertEquals(published.organizationVersionId(), laterRun.organizationVersionId());

        OrganizationVersionApplicationService restarted = new OrganizationVersionApplicationService(
                fixture.database(), fixture.organizations(), fixture.publisher(), fixedClock());
        assertEquals(published, restarted.findPublished(ORG).orElseThrow());
    }

    @Test
    void publishedSnapshotIsReadOnlyAndNewPublishRetiresOnlyThePreviousVersion() {
        Fixture fixture = fixture();
        OrganizationVersionApplicationService versions = fixture.versions();
        OrganizationVersion first = versions.ensurePublishedVersion(ORG).value();

        OrganizationVersion draft = versions.createDraft(ORG, "owner-p2-01").value();
        assertEquals(OrganizationVersionStatus.DRAFT, draft.status());
        OrganizationVersion changed = draft.withSnapshot(
                List.of(new RoleDefinition(ROLE, ORG, "Reader v2", "updated", List.of(requirement()))),
                draft.profiles(), draft.assignments());
        OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> updated =
                versions.updateDraft(changed, draft.version());
        assertEquals(OrganizationVersionApplicationService.Outcome.UPDATED, updated.outcome());

        OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> published =
                versions.publish(updated.value().organizationVersionId(), updated.value().version());
        assertEquals(OrganizationVersionApplicationService.Outcome.PUBLISHED, published.outcome());
        assertEquals(OrganizationVersionStatus.PUBLISHED, published.value().status());
        assertEquals(OrganizationVersionStatus.RETIRED,
                versions.find(first.organizationVersionId()).orElseThrow().status());
        assertEquals("Reader v2", published.value().roles().getFirst().name());
        OrganizationVersionDiff diff = versions.diff(first.organizationVersionId(),
                published.value().organizationVersionId()).value();
        assertTrue(diff.roles().changed().contains(ROLE));
        assertTrue(diff.profiles().isEmpty());
        assertTrue(diff.assignments().isEmpty());
        assertEquals(OrganizationVersionApplicationService.Outcome.IDEMPOTENT,
                versions.publish(published.value().organizationVersionId(), 999).outcome());

        OrganizationVersionApplicationService restarted = new OrganizationVersionApplicationService(
                fixture.database(), fixture.organizations(), fixture.publisher(), fixedClock());
        assertEquals(published.value(), restarted.find(published.value().organizationVersionId()).orElseThrow());
    }

    @Test
    void staleDraftAndIncompatibleExecutorAreRejectedWithoutMutatingPublishedSnapshot() {
        Fixture fixture = fixture();
        OrganizationVersionApplicationService versions = fixture.versions();
        versions.ensurePublishedVersion(ORG);
        OrganizationVersion draft = versions.createDraft(ORG, "owner-p2-01").value();
        OrganizationVersion changed = draft.withSnapshot(draft.roles(), draft.profiles(),
                List.of(new ExecutorAssignment(new StableId("assignment-p2-01-bad"), ORG,
                        PROFILE, new StableId("executor-missing-p2-01"), 0,
                        NOW.minusSeconds(1), NOW.plusSeconds(60))));
        OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> invalid =
                versions.updateDraft(changed, draft.version());
        assertEquals(OrganizationVersionApplicationService.Outcome.NOT_FOUND, invalid.outcome());
        assertEquals("EXECUTOR_NOT_FOUND", invalid.error().code());

        OrganizationVersion valid = draft.withSnapshot(draft.roles(), draft.profiles(), draft.assignments());
        OrganizationVersion missingPrimary = draft.withSnapshot(draft.roles(), draft.profiles(),
                List.of(new ExecutorAssignment(new StableId("assignment-p2-01-backup-only"), ORG,
                        PROFILE, EXECUTOR, 1, NOW.minusSeconds(1), NOW.plusSeconds(60))));
        OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> noPrimary =
                versions.updateDraft(missingPrimary, draft.version());
        assertEquals(OrganizationVersionApplicationService.Outcome.REJECTED, noPrimary.outcome());
        assertEquals("PRIMARY_ASSIGNMENT_REQUIRED", noPrimary.error().code());

        OrganizationVersionApplicationService.ServiceResult<OrganizationVersion> updated =
                versions.updateDraft(valid, draft.version());
        assertEquals(OrganizationVersionApplicationService.Outcome.UPDATED, updated.outcome());
        assertEquals(OrganizationVersionApplicationService.Outcome.CONFLICT,
                versions.updateDraft(valid, draft.version()).outcome());
        assertEquals(OrganizationVersionStatus.PUBLISHED,
                versions.findPublished(ORG).orElseThrow().status());
        assertEquals(OrganizationVersionApplicationService.Outcome.PUBLISHED,
                versions.publish(updated.value().organizationVersionId(), updated.value().version()).outcome());

        OrganizationVersionApplicationService otherInstance = new OrganizationVersionApplicationService(
                fixture.database(), fixture.organizations(), fixture.publisher(), fixedClock());
        OrganizationVersion concurrentDraft = otherInstance.createDraft(ORG, "owner-p2-01-b").value();
        OrganizationVersion firstRead = versions.find(concurrentDraft.organizationVersionId()).orElseThrow();
        OrganizationVersion secondRead = otherInstance.find(concurrentDraft.organizationVersionId()).orElseThrow();
        assertEquals(OrganizationVersionApplicationService.Outcome.UPDATED,
                versions.updateDraft(firstRead, firstRead.version()).outcome());
        assertEquals(OrganizationVersionApplicationService.Outcome.CONFLICT,
                otherInstance.updateDraft(secondRead, secondRead.version()).outcome());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("organization-version.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR, "fake-adapter",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()),
                "register-p2-01"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR, 10,
                ExecutorStatus.AVAILABLE, "ready"));
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Version Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Reader", "read role",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Reader profile",
                "instructions", "memory:version", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-p2-01"),
                ORG, PROFILE, EXECUTOR, 0, NOW.minusSeconds(1), NOW.plusSeconds(3600)));

        Path root = tempDir.resolve("resource-root");
        try {
            Files.createDirectories(root);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file", root.toString(),
                false, true, List.of(), null, "version test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        return new Fixture(database, organizations, resources, missions, publisher);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "read", SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static CapabilityRequirement requirement() {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database,
                           OrganizationApplicationService organizations,
                           ResourceSpaceApplicationService resources,
                           MissionApplicationService missions,
                           RecordingPublisher publisher) {
        OrganizationVersionApplicationService versions() {
            return new OrganizationVersionApplicationService(database, organizations,
                    publisher, fixedClock());
        }
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<EventEnvelope> events = new ArrayList<>();

        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            events.add(event.envelope());
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
