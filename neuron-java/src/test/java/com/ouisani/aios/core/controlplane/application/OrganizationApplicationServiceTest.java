package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class OrganizationApplicationServiceTest {

    private static final StableId ORG = new StableId("org-p1-06");
    private static final StableId ROLE = new StableId("role-p1-06");
    private static final StableId PROFILE = new StableId("profile-p1-06");
    private static final StableId EXECUTOR = new StableId("executor-p1-06");
    private static final StableId CAPABILITY = new StableId("cap-p1-06");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void persistsOrganizationRoleProfileAssignmentAndRestoresAfterRestart() throws Exception {
        RecordingPublisher publisher = new RecordingPublisher();
        SqliteConnectionFactory database = database();
        ExecutorRegistry registry = readyRegistry(database, new RecordingPublisher());
        OrganizationApplicationService service = service(database, registry, publisher);

        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                service.createOrganization(new Organization(ORG, "Alpha Org", OrganizationStatus.ACTIVE))
                        .outcome());
        RoleDefinition role = role();
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                service.createRole(role).outcome());
        AgentProfile profile = profile(true);
        assertEquals(OrganizationApplicationService.Outcome.CREATED,
                service.createProfile(profile).outcome());
        ExecutorAssignment assignment = assignment();
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedAssignment> created =
                service.createAssignment(assignment);
        assertEquals(OrganizationApplicationService.Outcome.CREATED, created.outcome());
        assertEquals(0, created.value().version());
        assertEquals(List.of(ControlPlaneEvent.Type.ORGANIZATION_CREATED,
                        ControlPlaneEvent.Type.ROLE_CREATED,
                        ControlPlaneEvent.Type.AGENT_PROFILE_CREATED,
                        ControlPlaneEvent.Type.ASSIGNMENT_CREATED),
                publisher.events.stream().map(EventEnvelope::type).toList());

        try (Connection connection = database.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT version FROM schema_migrations ORDER BY version");
             ResultSet rows = statement.executeQuery()) {
            List<Integer> versions = new ArrayList<>();
            while (rows.next()) versions.add(rows.getInt(1));
            assertFalse(versions.isEmpty());
            assertTrue(versions.contains(29), "organization migration must be installed");
            assertEquals(IntStream.rangeClosed(1, versions.getLast()).boxed().toList(), versions,
                    "migration versions must remain contiguous through the current schema");
        }

        ExecutorRegistry restartedRegistry = readyRegistry(database, new RecordingPublisher());
        OrganizationApplicationService restarted = service(database, restartedRegistry,
                new RecordingPublisher());
        assertEquals("Alpha Org", restarted.findOrganization(ORG).orElseThrow().value().name());
        assertEquals(ROLE, restarted.findProfile(PROFILE).orElseThrow().value().roleId());
        assertEquals(EXECUTOR, restarted.findAssignment(assignment.assignmentId()).orElseThrow()
                .value().executorId());
    }

    @Test
    void assignmentRequiresAvailableCompatibleExecutorAndCorrectOwnership() {
        RecordingPublisher publisher = new RecordingPublisher();
        SqliteConnectionFactory database = database();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR.value(), "fake-adapter",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(), "register-p1-06"));
        OrganizationApplicationService service = service(database, registry, publisher);
        service.createOrganization(new Organization(ORG, "Alpha Org", OrganizationStatus.ACTIVE));
        service.createRole(role());
        service.createProfile(profile(true));

        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedAssignment> rejected =
                service.createAssignment(assignment());
        assertEquals(OrganizationApplicationService.Outcome.REJECTED, rejected.outcome());
        assertEquals("EXECUTOR_NOT_ASSIGNABLE", rejected.error().code());

        AgentProfile other = new AgentProfile(new StableId("profile-other"),
                new StableId("org-other"), ROLE, "Other", "", "scope", true);
        assertEquals("ORGANIZATION_NOT_FOUND",
                service.createProfile(other).error().code());
    }

    @Test
    void optimisticVersionConflictAndImpactPreviewDoNotCascadeEvidence() {
        RecordingPublisher publisher = new RecordingPublisher();
        SqliteConnectionFactory database = database();
        ExecutorRegistry registry = readyRegistry(database, publisher);
        OrganizationApplicationService service = service(database, registry, publisher);
        service.createOrganization(new Organization(ORG, "Alpha Org", OrganizationStatus.ACTIVE));
        service.createRole(role());
        service.createProfile(profile(true));
        service.createAssignment(assignment());

        Organization renamed = new Organization(ORG, "Renamed", OrganizationStatus.ACTIVE);
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedOrganization> updated =
                service.updateOrganization(renamed, 0);
        assertEquals(OrganizationApplicationService.Outcome.UPDATED, updated.outcome());
        assertEquals(1, updated.value().version());
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedOrganization> conflict =
                service.updateOrganization(renamed, 0);
        assertEquals(OrganizationApplicationService.Outcome.CONFLICT, conflict.outcome());
        assertEquals("VERSION_CONFLICT", conflict.error().code());

        OrganizationRepository.ImpactCounts preview = service.previewOrganization(ORG);
        assertEquals(1, preview.roleCount());
        assertEquals(1, preview.profileCount());
        assertEquals(1, preview.assignmentCount());
        assertTrue(preview.evidenceReferencesPreserved());
        assertEquals(1, service.previewProfile(PROFILE).assignmentCount());
        assertTrue(service.previewProfile(PROFILE).evidenceReferencesPreserved());
        assertTrue(service.previewAssignment(new StableId("assignment-p1-06"))
                .evidenceReferencesPreserved());

        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedProfile> inactive =
                service.deactivateProfile(PROFILE, 0);
        assertEquals(OrganizationApplicationService.Outcome.UPDATED, inactive.outcome());
        assertFalse(inactive.value().value().active());
        assertEquals(OrganizationApplicationService.Outcome.CONFLICT,
                service.deactivateProfile(PROFILE, 0).outcome());
        assertEquals(1, service.previewOrganization(ORG).assignmentCount(),
                "deactivating a profile must retain assignment history");
    }

    @Test
    void archiveIsVersionedAndAssignmentsCannotBeAddedToArchivedOrganization() {
        RecordingPublisher publisher = new RecordingPublisher();
        SqliteConnectionFactory database = database();
        ExecutorRegistry registry = readyRegistry(database, publisher);
        OrganizationApplicationService service = service(database, registry, publisher);
        service.createOrganization(new Organization(ORG, "Alpha Org", OrganizationStatus.ACTIVE));
        service.createRole(role());
        service.createProfile(profile(true));
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedOrganization> archived =
                service.archiveOrganization(ORG, 0);
        assertEquals(OrganizationApplicationService.Outcome.UPDATED, archived.outcome());
        assertEquals(OrganizationStatus.ARCHIVED, archived.value().value().status());
        OrganizationApplicationService.ServiceResult<OrganizationRepository.VersionedAssignment> rejected =
                service.createAssignment(assignment());
        assertEquals("ORGANIZATION_ARCHIVED", rejected.error().code());
    }

    private OrganizationApplicationService service(SqliteConnectionFactory database,
                                                    ExecutorRegistry registry,
                                                    RecordingPublisher publisher) {
        return new OrganizationApplicationService(database, registry, publisher, fixedClock());
    }

    private ExecutorRegistry readyRegistry(SqliteConnectionFactory database,
                                           RecordingPublisher publisher) {
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, fixedClock());
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR.value(), "fake-adapter",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()),
                "register-p1-06"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR, 100,
                ExecutorStatus.AVAILABLE, "ready"));
        return registry;
    }

    private SqliteConnectionFactory database() {
        return new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("organization.sqlite3")));
    }

    private static Clock fixedClock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "inspection", SchemaVersion.V1_0,
                Set.of("inspect"), GovernanceLevel.MANAGED);
    }

    private static CapabilityRequirement requirement() {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("inspect"), GovernanceLevel.MANAGED);
    }

    private static RoleDefinition role() {
        return new RoleDefinition(ROLE, ORG, "Researcher", "offline role",
                List.of(requirement()));
    }

    private static AgentProfile profile(boolean active) {
        return new AgentProfile(PROFILE, ORG, ROLE, "Analyst", "instructions",
                "memory:org-p1-06", active);
    }

    private static ExecutorAssignment assignment() {
        return new ExecutorAssignment(new StableId("assignment-p1-06"), ORG, PROFILE,
                EXECUTOR, 0, NOW.minusSeconds(1), NOW.plusSeconds(3_600));
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        private final List<EventEnvelope> events = new ArrayList<>();

        @Override
        public synchronized PublishResult publish(com.ouisani.aios.core.controlplane.event.ControlPlaneEvent event) {
            events.add(event.envelope());
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
