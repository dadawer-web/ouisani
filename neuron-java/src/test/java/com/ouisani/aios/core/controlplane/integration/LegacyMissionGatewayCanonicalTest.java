package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.MissionGateway;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.MissionPlanRepository;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.PolicyVersionApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.application.SqliteRunControlJournal;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.MissionStatus;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunStatus;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.mission.MissionManager;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyMissionGatewayCanonicalTest {

    private static final StableId ORG = new StableId("org-gateway-canonical");
    private static final StableId SPACE = new StableId("space-gateway-canonical");
    private static final StableId POLICY = new StableId("policy-gateway-canonical");
    private static final StableId BINDING = new StableId("binding-gateway-canonical");
    private static final StableId MISSION = new StableId("mission-gateway-canonical");
    private static final StableId RUN = new StableId("run-gateway-canonical");
    private static final StableId NODE = new StableId("node-gateway-canonical");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void ensureForRunUsesCanonicalMissionPlanAndRunWithStableIdentity() throws Exception {
        Path previous = Path.of(".aios", "missions.json");
        MissionManager legacy = MissionManager.instance();
        legacy.setStoreFileForTest(tempDir.resolve("legacy-missions.json"));
        legacy.clearForTesting();
        try {
            Fixture fixture = fixture();
            MissionSpec mission = new MissionSpec(MISSION, ORG, SPACE,
                    new PolicySetRef(POLICY, 1), "canonical gateway mission",
                    List.of("report.txt"), List.of("report is stored"));
            PlanVersion plan = new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                    List.of(new PlanNode(NODE, "inspect", "inspect report", List.of())));
            MissionGateway.MissionStart request = new MissionGateway.MissionStart(
                    RUN, ORG, new StableId("profile-gateway"), new StableId("executor-gateway"),
                    mission.goal(), "trace-gateway", mission, plan, BINDING, "gateway-test");

            LegacyMissionGateway gateway = new LegacyMissionGateway(fixture.missions);
            assertEquals(MISSION, gateway.ensureForRun(request).missionId());
            assertEquals(MISSION, gateway.ensureForRun(request).missionId());

            MissionPlanRepository.VersionedMission stored = fixture.missions
                    .findMission(MISSION).orElseThrow();
            assertEquals(MissionStatus.CONFIRMED, stored.status());
            assertEquals(plan, fixture.missions.findPlan(MISSION, 1).orElseThrow());
            assertTrue(fixture.missions.findRun(RUN).isPresent());
            assertEquals(1, countTable(fixture.database, "control_plane_runs"));
            assertTrue(legacy.get(MISSION.value()).isEmpty(),
                    "ensureForRun must not create a legacy JSON mission");
        } finally {
            legacy.setStoreFileForTest(previous);
        }
    }

    @Test
    void legacyOnlyConstructionFailsClosedWithoutWritingJson() throws Exception {
        Path previous = Path.of(".aios", "missions.json");
        MissionManager legacy = MissionManager.instance();
        legacy.setStoreFileForTest(tempDir.resolve("legacy-fail-closed.json"));
        legacy.clearForTesting();
        try {
            MissionGateway.MissionStart request = new MissionGateway.MissionStart(
                    RUN, ORG, new StableId("profile-gateway"), new StableId("executor-gateway"),
                    "legacy request", "trace-gateway");
            assertThrows(IllegalStateException.class,
                    () -> new LegacyMissionGateway(legacy).ensureForRun(request));
            assertTrue(legacy.get(MISSION.value()).isEmpty());
        } finally {
            legacy.setStoreFileForTest(previous);
        }
    }

    @Test
    void observationAndAcceptanceUseCanonicalRunTimelineEvidenceAndAreIdempotent() throws Exception {
        Fixture fixture = fixture();
        MissionSpec mission = new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "canonical observation mission",
                List.of("report.txt"), List.of("report is accepted"));
        PlanVersion plan = new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(NODE, "inspect", "inspect report", List.of())));
        MissionGateway.MissionStart start = new MissionGateway.MissionStart(
                RUN, ORG, new StableId("profile-observation"),
                new StableId("executor-observation"), mission.goal(), "trace-start-observation",
                mission, plan, BINDING, "gateway-observation-test");
        LegacyMissionGateway gateway = new LegacyMissionGateway(fixture.missions);
        gateway.ensureForRun(start);

        MissionGateway.RunObservation observation = new MissionGateway.RunObservation(
                new MissionGateway.MissionLink(MISSION), RUN,
                new StableId("executor-observation"), MissionGateway.RunStatus.RUNNING,
                "progress report", "trace-observation");
        gateway.observeRun(observation);
        gateway.observeRun(observation);

        assertEquals(RunStatus.RUNNING, fixture.missions.findRun(RUN).orElseThrow().status());
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM timeline_events WHERE event_type='RUN_PROGRESS'"));

        MissionGateway.RunAcceptance acceptance = new MissionGateway.RunAcceptance(
                new MissionGateway.MissionLink(MISSION), RUN, "accepted report",
                "trace-acceptance");
        gateway.accept(acceptance);
        gateway.accept(acceptance);

        assertEquals(MissionStatus.COMPLETED, fixture.missions.findMission(MISSION).orElseThrow().status());
        assertEquals(RunStatus.SUCCEEDED, fixture.missions.findRun(RUN).orElseThrow().status());
        SqliteRunControlJournal journal = new SqliteRunControlJournal(fixture.database);
        assertTrue(journal.events(ORG, RUN).stream().anyMatch(event ->
                event.type() == ControlPlaneEvent.Type.RUN_PROGRESS));
        assertTrue(journal.events(ORG, RUN).stream().anyMatch(event ->
                event.type() == ControlPlaneEvent.Type.RUN_COMPLETED));
        assertEquals(2, count(fixture.database,
                "SELECT COUNT(*) FROM evidence_records WHERE run_id='" + RUN.value() + "'"));
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM mission_specs WHERE mission_id='" + MISSION.value()
                        + "' AND status='COMPLETED'"));
    }

    @Test
    void observationTraceConflictFailsClosedWithoutAddingAnotherFact() throws Exception {
        Fixture fixture = fixture();
        MissionSpec mission = new MissionSpec(MISSION, ORG, SPACE,
                new PolicySetRef(POLICY, 1), "canonical conflict mission",
                List.of("report.txt"), List.of("report is accepted"));
        PlanVersion plan = new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(NODE, "inspect", "inspect report", List.of())));
        LegacyMissionGateway gateway = new LegacyMissionGateway(fixture.missions);
        gateway.ensureForRun(new MissionGateway.MissionStart(
                RUN, ORG, new StableId("profile-conflict"), new StableId("executor-conflict"),
                mission.goal(), "trace-start-conflict", mission, plan, BINDING, "gateway-conflict-test"));
        gateway.observeRun(new MissionGateway.RunObservation(
                new MissionGateway.MissionLink(MISSION), RUN,
                new StableId("executor-conflict"), MissionGateway.RunStatus.RUNNING,
                "first summary", "trace-conflict"));

        assertThrows(IllegalStateException.class, () -> gateway.observeRun(
                new MissionGateway.RunObservation(new MissionGateway.MissionLink(MISSION), RUN,
                        new StableId("executor-conflict"), MissionGateway.RunStatus.RUNNING,
                        "different summary", "trace-conflict")));
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM timeline_events WHERE event_type='RUN_PROGRESS'"));
        assertEquals(RunStatus.RUNNING, fixture.missions.findRun(RUN).orElseThrow().status());
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("gateway-canonical.sqlite3")));
        DomainEventPublisher publisher = event -> new DomainEventPublisher.PublishResult(
                DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "test");
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        assertTrue(organizations.createOrganization(
                new Organization(ORG, "Gateway Organization", OrganizationStatus.ACTIVE)).accepted());
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        Path root = tempDir.resolve("gateway-space");
        Files.createDirectories(root);
        assertTrue(resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                root.toString(), false, true, List.of(), null, "test-only")).accepted());
        PolicySet legacyPolicy = new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE));
        assertTrue(resources.createPolicySet(legacyPolicy).accepted());
        assertTrue(resources.bindPolicy(new PolicyBinding(BINDING, ORG,
                legacyPolicy.policySet(), null, null)).accepted());

        PolicyVersionApplicationService policies = new PolicyVersionApplicationService(
                database, publisher, clock);
        PolicyVersionApplicationService.ServiceResult<?> imported = policies
                .importLegacyPolicy(legacyPolicy, "gateway-test");
        assertTrue(imported.accepted());
        var canonical = policies.find(POLICY_REF).orElseThrow();
        assertTrue(policies.bind(new PolicyVersionBinding(BINDING, ORG, POLICY_REF,
                "organization", "gateway", NOW, "gateway-test", canonical.sourceVersion(),
                canonical.validationDigest())).accepted());
        return new Fixture(database, new MissionApplicationService(database, organizations,
                resources, publisher, clock, policies));
    }

    private static final PolicySetRef POLICY_REF = new PolicySetRef(POLICY, 1);

    private static long countTable(SqliteConnectionFactory database, String table) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM " + table);
                 ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }

    private static long count(SqliteConnectionFactory database, String query) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(query);
                 ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }

    private record Fixture(SqliteConnectionFactory database, MissionApplicationService missions) {
    }
}
