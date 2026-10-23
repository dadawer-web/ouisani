package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.ExecutorRegistry;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.OrganizationApplicationService;
import com.ouisani.aios.core.controlplane.application.ResourceSpaceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.MissionStatus;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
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

import static org.junit.jupiter.api.Assertions.*;

class LegacyMissionCanonicalImporterTest {

    private static final StableId ORG = new StableId("org-legacy-migration");
    private static final StableId SPACE = new StableId("space-legacy-migration");
    private static final StableId POLICY = new StableId("policy-legacy-migration");
    private static final StableId BINDING = new StableId("binding-legacy-migration");
    private static final StableId NODE = new StableId("node-legacy-migration");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void importsWithExplicitScopePersistsMarkerAndIsIdempotentAfterRestart() throws Exception {
        MissionManager manager = MissionManager.instance();
        Path previous = Path.of(".aios", "missions.json");
        manager.setStoreFileForTest(tempDir.resolve("legacy-missions.json"));
        manager.clearForTesting();
        try {
            MissionManager.Mission legacy = manager.create("legacy report mission", "ready", "inspect",
                    MissionManager.MissionStatus.PLANNED);
            Fixture fixture = fixture();
            MissionSpec mission = new MissionSpec(new StableId(legacy.missionId()), ORG, SPACE,
                    new PolicySetRef(POLICY, 1), "legacy report mission",
                    List.of("report.txt"), List.of("report exists"));
            PlanVersion plan = new PlanVersion(mission.missionId(), 1, PlanSource.TEMPLATE,
                    List.of(new PlanNode(NODE, "inspect", "read the report source", List.of())));
            LegacyMissionCanonicalImporter importer = new LegacyMissionCanonicalImporter(
                    new LegacyMissionAdapter(manager), fixture.missions,
                    new LegacyMissionMigrationRepository(fixture.database), fixedClock());
            LegacyMissionCanonicalImporter.MigrationRequest request =
                    new LegacyMissionCanonicalImporter.MigrationRequest(
                            mission.missionId(), mission, plan, "migration-test",
                            tempDir.resolve("legacy-backup.json").toString());

            LegacyMissionCanonicalImporter.ImportResult first = importer.importOne(request);
            assertEquals(LegacyMissionCanonicalImporter.Outcome.MIGRATED, first.outcome());
            assertEquals(MissionStatus.CONFIRMED,
                    fixture.missions.findMission(mission.missionId()).orElseThrow().status());
            assertEquals(plan, fixture.missions.findPlan(mission.missionId(), 1).orElseThrow());
            assertEquals(3, count(fixture.database, "timeline_events"));
            assertEquals(3, count(fixture.database, "transactional_outbox"));
            assertEquals(3, countWhere(fixture.database, "timeline_events", "trace_id",
                    "legacy-mission-import/migration-test"));

            LegacyMissionCanonicalImporter.ImportResult duplicate = importer.importOne(request);
            assertEquals(LegacyMissionCanonicalImporter.Outcome.IDEMPOTENT, duplicate.outcome());
            assertEquals(3, count(fixture.database, "timeline_events"));
            assertEquals(3, count(fixture.database, "transactional_outbox"));

            LegacyMissionMigrationRepository restartedMarkers =
                    new LegacyMissionMigrationRepository(fixture.database);
            assertEquals(first.marker(), restartedMarkers.find(mission.missionId()).orElseThrow());
        } finally {
            manager.setStoreFileForTest(previous);
        }
    }

    @Test
    void goalMismatchIsRejectedWithoutCanonicalWritesOrMarker() throws Exception {
        MissionManager manager = MissionManager.instance();
        Path previous = Path.of(".aios", "missions.json");
        manager.setStoreFileForTest(tempDir.resolve("legacy-missions-conflict.json"));
        manager.clearForTesting();
        try {
            MissionManager.Mission legacy = manager.create("source goal", "ready", "inspect",
                    MissionManager.MissionStatus.PLANNED);
            Fixture fixture = fixture();
            StableId missionId = new StableId(legacy.missionId());
            MissionSpec mismatched = new MissionSpec(missionId, ORG, SPACE,
                    new PolicySetRef(POLICY, 1), "different goal", List.of(), List.of());
            PlanVersion plan = new PlanVersion(missionId, 1, PlanSource.TEMPLATE,
                    List.of(new PlanNode(NODE, "inspect", "read", List.of())));
            LegacyMissionCanonicalImporter importer = new LegacyMissionCanonicalImporter(
                    new LegacyMissionAdapter(manager), fixture.missions,
                    new LegacyMissionMigrationRepository(fixture.database), fixedClock());

            LegacyMissionCanonicalImporter.ImportResult result = importer.importOne(
                    new LegacyMissionCanonicalImporter.MigrationRequest(missionId, mismatched, plan,
                            "migration-test", "backup.json"));
            assertEquals(LegacyMissionCanonicalImporter.Outcome.CONFLICT, result.outcome());
            assertEquals("LEGACY_MISSION_GOAL_MISMATCH", result.code());
            assertEquals(0, count(fixture.database, "mission_specs"));
            assertEquals(0, count(fixture.database, "legacy_mission_migration_markers"));
        } finally {
            manager.setStoreFileForTest(previous);
        }
    }

    private Fixture fixture() throws Exception {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("legacy-migration.sqlite3")));
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, fixedClock());
        assertTrue(organizations.createOrganization(
                new Organization(ORG, "Legacy Migration Org", OrganizationStatus.ACTIVE)).accepted());
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, fixedClock());
        Path space = tempDir.resolve("legacy-space");
        Files.createDirectories(space);
        assertTrue(resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                space.toString(), false, true, List.of(), null, "migration-test")).accepted());
        assertTrue(resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE))).accepted());
        assertTrue(resources.bindPolicy(new PolicyBinding(BINDING, ORG,
                new PolicySetRef(POLICY, 1), null, null)).accepted());
        return new Fixture(database, new MissionApplicationService(database, organizations,
                resources, publisher, fixedClock()));
    }

    private static long count(SqliteConnectionFactory database, String table) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM " + table);
                 ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }

    private static long countWhere(SqliteConnectionFactory database, String table, String column,
                                   String value) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?")) {
                statement.setString(1, value);
                try (ResultSet rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    return rows.getLong(1);
                }
            }
        });
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, MissionApplicationService missions) {
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        @Override
        public PublishResult publish(ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
