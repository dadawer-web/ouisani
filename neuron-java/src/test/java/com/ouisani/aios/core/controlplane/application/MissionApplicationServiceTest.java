package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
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
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEffect;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRisk;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRule;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MissionApplicationServiceTest {

    private static final StableId ORG = new StableId("org-p1-08");
    private static final StableId SPACE = new StableId("space-p1-08");
    private static final StableId POLICY = new StableId("policy-p1-08");
    private static final StableId BINDING = new StableId("binding-p1-08");
    private static final StableId MISSION = new StableId("mission-p1-08");
    private static final StableId NODE_A = new StableId("node-a");
    private static final StableId NODE_B = new StableId("node-b");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void fixedPlanSubmissionIsDurableAndStartIsIdempotent() throws Exception {
        Fixture fixture = fixture();
        MissionApplicationService service = fixture.missions;
        MissionSpec mission = mission();

        assertEquals(MissionApplicationService.Outcome.CREATED,
                service.createMission(mission).outcome());
        assertEquals(MissionApplicationService.Outcome.CREATED,
                service.publishPlan(plan(1, "first")).outcome());
        assertEquals(MissionApplicationService.Outcome.UPDATED,
                service.confirmPlan(MISSION, 1).outcome());

        MissionApplicationService.StartRunRequest request =
                new MissionApplicationService.StartRunRequest(MISSION, 1, "start-p1-08");
        MissionApplicationService.ServiceResult<RunRecord> first = service.startRun(request);
        MissionApplicationService.ServiceResult<RunRecord> duplicate = service.startRun(request);
        assertEquals(MissionApplicationService.Outcome.CREATED, first.outcome());
        assertEquals(MissionApplicationService.Outcome.IDEMPOTENT, duplicate.outcome());
        assertEquals(first.value().runId(), duplicate.value().runId());
        assertEquals(1, first.value().planVersion());
        assertNotEquals("workflow-p1-08", first.value().runId().value(),
                "control-plane Run must not reuse workflowId");
        assertEquals(com.ouisani.aios.core.controlplane.domain.mission.RunStatus.SUBMITTED,
                first.value().status());

        try (Connection connection = fixture.database.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM timeline_events WHERE mission_id = ?");) {
            statement.setString(1, MISSION.value());
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(4, rows.getInt(1), "mission/plan/confirm/run state has four events");
            }
        }
        assertEquals(4, count(fixture.database, "transactional_outbox"));

        Fixture restarted = fixtureForExistingDatabase(fixture.database);
        assertEquals(first.value().runId(), restarted.missions
                .findRun(first.value().runId()).orElseThrow().runId());
        assertEquals("first", restarted.missions.findPlan(MISSION, 1).orElseThrow()
                .nodes().get(0).description());
        assertEquals(com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations.all().stream()
                        .map(com.ouisani.aios.core.persistence.sqlite.SqliteMigration::version)
                        .toList(),
                migrationVersions(fixture.database));
    }

    @Test
    void planVersionsAreAppendOnlyAndOldRunsKeepTheirPlan() {
        Fixture fixture = fixture();
        MissionApplicationService service = fixture.missions;
        service.createMission(mission());
        service.publishPlan(plan(1, "old")).outcome();
        service.confirmPlan(MISSION, 1);
        RunRecord oldRun = service.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "old-run")).value();

        assertEquals(MissionApplicationService.Outcome.CREATED,
                service.publishPlan(plan(2, "new")).outcome());
        assertEquals(MissionApplicationService.Outcome.UPDATED,
                service.confirmPlan(MISSION, 2).outcome());
        RunRecord newRun = service.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 2, "new-run")).value();

        assertEquals(1, service.findRun(oldRun.runId()).orElseThrow().planVersion());
        assertEquals(2, service.findRun(newRun.runId()).orElseThrow().planVersion());
        assertEquals("old", service.findPlan(MISSION, 1).orElseThrow().nodes().get(0).description());
        assertEquals("new", service.findPlan(MISSION, 2).orElseThrow().nodes().get(0).description());
        assertEquals(MissionApplicationService.Outcome.CONFLICT,
                service.publishPlan(plan(2, "different")).outcome());
    }

    @Test
    void idempotencyKeyCannotSelectASecondPlanVersion() {
        Fixture fixture = fixture();
        MissionApplicationService service = fixture.missions;
        service.createMission(mission());
        service.publishPlan(plan(1, "first"));
        service.confirmPlan(MISSION, 1);
        RunRecord original = service.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "same-start-key")).value();

        service.publishPlan(plan(2, "second"));
        service.confirmPlan(MISSION, 2);
        MissionApplicationService.ServiceResult<RunRecord> conflict = service.startRun(
                new MissionApplicationService.StartRunRequest(MISSION, 2, "same-start-key"));

        assertEquals(MissionApplicationService.Outcome.CONFLICT, conflict.outcome());
        assertEquals("IDEMPOTENCY_KEY_CONFLICT", conflict.error().code());
        assertEquals(original.runId(), service.findRun(original.runId()).orElseThrow().runId());
        assertEquals(1, count(fixture.database, "control_plane_runs"));
    }

    @Test
    void missionRejectsUnboundPolicyWithoutWritingState() {
        Fixture fixture = fixture();
        MissionSpec invalid = new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(new StableId("missing-policy"), 1), "invalid", List.of(), List.of());
        MissionApplicationService.ServiceResult<?> rejected = fixture.missions.createMission(invalid);
        assertEquals(MissionApplicationService.Outcome.NOT_FOUND, rejected.outcome());
        assertEquals("POLICY_SET_NOT_FOUND", rejected.error().code());
        assertEquals(0, count(fixture.database, "mission_specs"));
    }

    @Test
    void mountedCanonicalPolicyBindingIsCopiedToRunWithoutChangingLegacyReadCompatibility() {
        Fixture fixture = fixture();
        PolicyVersionApplicationService policies = new PolicyVersionApplicationService(
                fixture.database, new RecordingPublisher(), fixedClock());
        PolicyRule read = new PolicyRule(new StableId("rule-read-canonical"), "*",
                new StableId("cap-read"), SPACE.value(), "always", PolicyEffect.ALLOW,
                PolicyRisk.LOW, null, Duration.ofMinutes(5), 1);
        PolicyVersionApplicationService.ServiceResult<com.ouisani.aios.core.controlplane.domain.resource.PolicyVersion>
                draft = policies.createDraft(ORG, POLICY, "test-operator", "local", List.of(read));
        assertTrue(draft.accepted());
        var published = policies.publish(draft.value().policySet(), draft.value().lockVersion(),
                true, "test-operator");
        assertTrue(published.accepted());
        var binding = new PolicyVersionBinding(new StableId("canonical-binding-p1-08"), ORG,
                published.value().policySet(), "*", SPACE.value(), NOW, "test-operator",
                null, published.value().validationDigest());
        assertTrue(policies.bind(binding).accepted());

        MissionApplicationService canonicalMissions = new MissionApplicationService(
                fixture.database, fixture.organizations, fixture.resources,
                new RecordingPublisher(), fixedClock(), policies);
        assertTrue(canonicalMissions.createMission(mission()).accepted());
        assertTrue(canonicalMissions.publishPlan(plan(1, "canonical")).accepted());
        assertTrue(canonicalMissions.confirmPlan(MISSION, 1).accepted());
        RunRecord run = canonicalMissions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "canonical-start")).value();

        var runBinding = policies.findRunBinding(run.runId()).orElseThrow();
        assertEquals(run.runId(), runBinding.runId());
        assertEquals(binding.bindingId(), runBinding.bindingId());
        assertEquals(published.value().validationDigest(), runBinding.validationDigest());
    }

    @Test
    void mountedCanonicalCompositionRejectsLegacyPolicyFallback() {
        Fixture fixture = fixture();
        StableId unboundPolicy = new StableId("policy-without-canonical-version");
        StableId unboundMission = new StableId("mission-without-canonical-version");
        fixture.resources.createPolicySet(new PolicySet(
                new PolicySetRef(unboundPolicy, 1), ORG, Set.of("read"), Set.of(SPACE)));
        fixture.resources.bindPolicy(new PolicyBinding(
                new StableId("legacy-binding-without-canonical"), ORG,
                new PolicySetRef(unboundPolicy, 1), null, null));

        PolicyVersionApplicationService policies = new PolicyVersionApplicationService(
                fixture.database, new RecordingPublisher(), fixedClock());
        MissionApplicationService canonicalMissions = new MissionApplicationService(
                fixture.database, fixture.organizations, fixture.resources,
                new RecordingPublisher(), fixedClock(), policies);
        assertTrue(canonicalMissions.createMission(new MissionSpec(unboundMission, ORG, SPACE,
                new PolicySetRef(unboundPolicy, 1), "must bind canonical policy", List.of(), List.of()))
                .accepted());
        assertTrue(canonicalMissions.publishPlan(new PlanVersion(unboundMission, 1,
                PlanSource.TEMPLATE, List.of(new PlanNode(new StableId("node-unbound"),
                        "inspect", "read", List.of())))).accepted());
        assertTrue(canonicalMissions.confirmPlan(unboundMission, 1).accepted());

        MissionApplicationService.ServiceResult<RunRecord> rejected = canonicalMissions.startRun(
                new MissionApplicationService.StartRunRequest(unboundMission, 1,
                        "canonical-required"));
        assertEquals(MissionApplicationService.Outcome.REJECTED, rejected.outcome());
        assertEquals("POLICY_BINDING_REQUIRED", rejected.error().code());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("mission-p1-08.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        organizations.createOrganization(new Organization(ORG, "Mission Org", OrganizationStatus.ACTIVE));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        try {
            Files.createDirectories(tempDir.resolve("mission-space"));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                tempDir.resolve("mission-space").toString(), false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock());
        return new Fixture(database, missions, organizations, resources);
    }

    private Fixture fixtureForExistingDatabase(SqliteConnectionFactory database) {
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        return new Fixture(database, new MissionApplicationService(
                database, organizations, resources, publisher, fixedClock()), organizations, resources);
    }

    private MissionSpec mission() {
        return new MissionSpec(MISSION, ORG, SPACE, new PolicySetRef(POLICY, 1),
                "offline mission", List.of("report.json"), List.of("report exists"));
    }

    private PlanVersion plan(long version, String description) {
        return new PlanVersion(MISSION, version, PlanSource.TEMPLATE,
                List.of(new PlanNode(NODE_A, "inspect", description, List.of()),
                        new PlanNode(NODE_B, "report", "write report", List.of(NODE_A))));
    }

    private static long count(SqliteConnectionFactory database, String table) {
        return com.ouisani.aios.core.persistence.sqlite.SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM " + table);
                 ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        });
    }

    private static List<Integer> migrationVersions(SqliteConnectionFactory database) {
        return com.ouisani.aios.core.persistence.sqlite.SqliteTransaction.execute(database, connection -> {
            List<Integer> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT version FROM schema_migrations ORDER BY version");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(rows.getInt(1));
            }
            return result;
        });
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, MissionApplicationService missions,
                           OrganizationApplicationService organizations,
                           ResourceSpaceApplicationService resources) {
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
