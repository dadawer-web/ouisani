package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Application boundary for the durable Organization/Profile/Assignment model.
 * It never starts an Agent or executes a Tool; ExecutorRegistry is consulted
 * only for capability and health compatibility before an Assignment is saved.
 */
public final class OrganizationApplicationService {

    private final SqliteConnectionFactory database;
    private final OrganizationRepository repository;
    private final ExecutorRegistry executorRegistry;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object writeLock = new Object();

    public OrganizationApplicationService(SqliteConnectionFactory database,
                                          ExecutorRegistry executorRegistry,
                                          DomainEventPublisher publisher) {
        this(database, executorRegistry, publisher, Clock.systemUTC());
    }

    public OrganizationApplicationService(SqliteConnectionFactory database,
                                          ExecutorRegistry executorRegistry,
                                           DomainEventPublisher publisher,
                                           Clock clock) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.repository = new OrganizationRepository(database);
        this.executorRegistry = Objects.requireNonNull(executorRegistry,
                "executor registry must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        // Keep the migration ownership visible at the application boundary;
        // the repository's idempotent runner does the actual work.
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
    }

    public ServiceResult<OrganizationRepository.VersionedOrganization> createOrganization(
            Organization value) {
        Objects.requireNonNull(value, "organization must not be null");
        synchronized (writeLock) {
            try {
                OrganizationRepository.VersionedOrganization created =
                        repository.insertOrganization(value, now());
                return publish(ServiceResult.created(created), event(
                        ControlPlaneEvent.Type.ORGANIZATION_CREATED, value, null, null,
                        Map.of("status", value.status().name())));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedRole> createRole(RoleDefinition value) {
        Objects.requireNonNull(value, "role must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            if (repository.findOrganization(value.organizationId()).isEmpty()) {
                return rejected("ORGANIZATION_NOT_FOUND", "organization is not found");
            }
            try {
                OrganizationRepository.VersionedRole created = repository.insertRole(value, now());
                return publish(ServiceResult.created(created), event(ControlPlaneEvent.Type.ROLE_CREATED,
                        organization(value.organizationId()), null, null,
                        Map.of("roleId", value.roleId().value(), "name", value.name())));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedProfile> createProfile(AgentProfile value) {
        Objects.requireNonNull(value, "agent profile must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            ServiceError relation = validateProfileRelation(value);
            if (relation != null) return rejected(relation);
            try {
                OrganizationRepository.VersionedProfile created = repository.insertProfile(value, now());
                return publish(ServiceResult.created(created), event(
                        ControlPlaneEvent.Type.AGENT_PROFILE_CREATED,
                        organization(value.organizationId()), value, null,
                        Map.of("displayName", value.displayName(), "active",
                                Boolean.toString(value.active()))));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedAssignment> createAssignment(
            ExecutorAssignment value) {
        Objects.requireNonNull(value, "assignment must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            ServiceError compatibility = validateAssignment(value);
            if (compatibility != null) return rejected(compatibility);
            try {
                OrganizationRepository.VersionedAssignment created =
                        repository.insertAssignment(value, now());
                return publish(ServiceResult.created(created), event(
                        ControlPlaneEvent.Type.ASSIGNMENT_CREATED,
                        organization(value.organizationId()), profile(value.agentProfileId()), value,
                        Map.of("priority", Integer.toString(value.priority()))));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedOrganization> updateOrganization(
            Organization value, long expectedVersion) {
        Objects.requireNonNull(value, "organization must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            try {
                OrganizationRepository.VersionedOrganization updated =
                        repository.updateOrganization(value, expectedVersion, now());
                return publish(ServiceResult.updated(updated), event(
                        ControlPlaneEvent.Type.ORGANIZATION_UPDATED, value, null, null,
                        Map.of("status", value.status().name(), "version",
                                Long.toString(updated.version()))));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedRole> updateRole(RoleDefinition value,
                                                                            long expectedVersion) {
        Objects.requireNonNull(value, "role must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            if (repository.findOrganization(value.organizationId()).isEmpty()) {
                return rejected("ORGANIZATION_NOT_FOUND", "organization is not found");
            }
            try {
                OrganizationRepository.VersionedRole updated =
                        repository.updateRole(value, expectedVersion, now());
                return publish(ServiceResult.updated(updated), event(ControlPlaneEvent.Type.ROLE_UPDATED,
                        organization(value.organizationId()), null, null,
                        Map.of("roleId", value.roleId().value(), "version",
                                Long.toString(updated.version()))));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedProfile> updateProfile(AgentProfile value,
                                                                                  long expectedVersion) {
        Objects.requireNonNull(value, "agent profile must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            ServiceError relation = validateProfileRelation(value);
            if (relation != null) return rejected(relation);
            try {
                OrganizationRepository.VersionedProfile updated =
                        repository.updateProfile(value, expectedVersion, now());
                return publish(ServiceResult.updated(updated), event(
                        ControlPlaneEvent.Type.AGENT_PROFILE_UPDATED,
                        organization(value.organizationId()), value, null,
                        Map.of("active", Boolean.toString(value.active()), "version",
                                Long.toString(updated.version()))));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<OrganizationRepository.VersionedAssignment> updateAssignment(
            ExecutorAssignment value, long expectedVersion) {
        Objects.requireNonNull(value, "assignment must not be null");
        synchronized (writeLock) {
            ServiceError lifecycle = rejectPublishedLifecycle(value.organizationId());
            if (lifecycle != null) return rejected(lifecycle);
            ServiceError compatibility = validateAssignment(value);
            if (compatibility != null) return rejected(compatibility);
            try {
                OrganizationRepository.VersionedAssignment updated =
                        repository.updateAssignment(value, expectedVersion, now());
                return publish(ServiceResult.updated(updated), event(
                        ControlPlaneEvent.Type.ASSIGNMENT_UPDATED,
                        organization(value.organizationId()), profile(value.agentProfileId()), value,
                        Map.of("version", Long.toString(updated.version()))));
            } catch (OrganizationRepository.RepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    /** Archives without deleting child rows or evidence references. */
    public ServiceResult<OrganizationRepository.VersionedOrganization> archiveOrganization(
            StableId organizationId, long expectedVersion) {
        OrganizationRepository.VersionedOrganization current =
                repository.findOrganization(organizationId).orElse(null);
        if (current == null) return rejected("ORGANIZATION_NOT_FOUND", "organization is not found");
        Organization archived = current.value().withStatus(OrganizationStatus.ARCHIVED);
        return updateOrganization(archived, expectedVersion);
    }

    /** Deactivates a Profile; Assignment rows and evidence are retained. */
    public ServiceResult<OrganizationRepository.VersionedProfile> deactivateProfile(
            StableId profileId, long expectedVersion) {
        OrganizationRepository.VersionedProfile current = repository.findProfile(profileId).orElse(null);
        if (current == null) return rejected("AGENT_PROFILE_NOT_FOUND", "agent profile is not found");
        AgentProfile inactive = new AgentProfile(current.value().agentProfileId(),
                current.value().organizationId(), current.value().roleId(),
                current.value().displayName(), current.value().instructions(),
                current.value().memoryScope(), false);
        return updateProfile(inactive, expectedVersion);
    }

    /** Expires an Assignment through a versioned update rather than cascading deletes. */
    public ServiceResult<OrganizationRepository.VersionedAssignment> expireAssignment(
            StableId assignmentId, long expectedVersion) {
        OrganizationRepository.VersionedAssignment current =
                repository.findAssignment(assignmentId).orElse(null);
        if (current == null) return rejected("ASSIGNMENT_NOT_FOUND", "assignment is not found");
        Instant expiry = Instant.ofEpochMilli(Math.max(now(),
                current.value().validFrom().toEpochMilli() + 1));
        if (current.value().validUntil() != null && current.value().validUntil().isBefore(expiry)) {
            expiry = current.value().validUntil();
        }
        ExecutorAssignment expired = new ExecutorAssignment(current.value().assignmentId(),
                current.value().organizationId(), current.value().agentProfileId(),
                current.value().executorId(), current.value().priority(),
                current.value().validFrom(), expiry);
        return updateAssignment(expired, expectedVersion);
    }

    public OrganizationRepository.ImpactCounts previewOrganization(StableId organizationId) {
        return repository.impact(organizationId);
    }

    public OrganizationRepository.ProfileImpact previewProfile(StableId profileId) {
        return repository.impactProfile(profileId);
    }

    public OrganizationRepository.AssignmentImpact previewAssignment(StableId assignmentId) {
        return repository.impactAssignment(assignmentId);
    }

    public Optional<OrganizationRepository.VersionedOrganization> findOrganization(StableId id) {
        return repository.findOrganization(id);
    }

    public List<OrganizationRepository.VersionedOrganization> findOrganizations() {
        return repository.findOrganizations();
    }

    public Optional<OrganizationRepository.VersionedRole> findRole(StableId id) {
        return repository.findRole(id);
    }

    public List<OrganizationRepository.VersionedRole> findRoles(StableId organizationId) {
        return repository.findRoles(organizationId);
    }

    public Optional<OrganizationRepository.VersionedProfile> findProfile(StableId id) {
        return repository.findProfile(id);
    }

    public List<OrganizationRepository.VersionedProfile> findProfiles(StableId organizationId) {
        return repository.findProfiles(organizationId);
    }

    public Optional<OrganizationRepository.VersionedAssignment> findAssignment(StableId id) {
        return repository.findAssignment(id);
    }

    public List<OrganizationRepository.VersionedAssignment> findAssignments(
            StableId organizationId, StableId agentProfileId) {
        return repository.findAssignments(organizationId, agentProfileId);
    }

    public List<OrganizationRepository.VersionedAssignment> findAssignments(StableId organizationId) {
        return repository.findAssignments(organizationId);
    }

    /** Exposes the injected registry to adjacent version validation services. */
    public ExecutorRegistry executorRegistry() {
        return executorRegistry;
    }

    private ServiceError validateProfileRelation(AgentProfile value) {
        OrganizationRepository.VersionedOrganization organization =
                repository.findOrganization(value.organizationId()).orElse(null);
        if (organization == null) return new ServiceError("ORGANIZATION_NOT_FOUND",
                "organization is not found");
        OrganizationRepository.VersionedRole role = repository.findRole(value.roleId()).orElse(null);
        if (role == null) return new ServiceError("ROLE_NOT_FOUND", "role is not found");
        if (!role.value().organizationId().equals(value.organizationId())) {
            return new ServiceError("ROLE_ORGANIZATION_MISMATCH", "role belongs to another organization");
        }
        return null;
    }

    /**
     * P1 is retained as a read/initialization facade.  Once a published
     * snapshot exists, mutating the legacy rows would create a second
     * Organization lifecycle and could change the meaning of a historical Run.
     */
    private ServiceError rejectPublishedLifecycle(StableId organizationId) {
        boolean published = SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT 1
                      FROM organization_versions
                     WHERE organization_id = ? AND status = 'PUBLISHED'
                     LIMIT 1
                    """)) {
                statement.setString(1, organizationId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
        return published ? new ServiceError("ORGANIZATION_VERSION_IMMUTABLE",
                "published organization configuration must be changed through a new draft") : null;
    }

    private ServiceError validateAssignment(ExecutorAssignment value) {
        OrganizationRepository.VersionedOrganization organization =
                repository.findOrganization(value.organizationId()).orElse(null);
        if (organization == null) return new ServiceError("ORGANIZATION_NOT_FOUND",
                "organization is not found");
        if (organization.value().status() == OrganizationStatus.ARCHIVED) {
            return new ServiceError("ORGANIZATION_ARCHIVED", "archived organization cannot receive assignments");
        }
        OrganizationRepository.VersionedProfile profile =
                repository.findProfile(value.agentProfileId()).orElse(null);
        if (profile == null) return new ServiceError("AGENT_PROFILE_NOT_FOUND",
                "agent profile is not found");
        if (!profile.value().organizationId().equals(value.organizationId())) {
            return new ServiceError("PROFILE_ORGANIZATION_MISMATCH",
                    "profile belongs to another organization");
        }
        if (!profile.value().active()) {
            return new ServiceError("AGENT_PROFILE_INACTIVE", "inactive profile cannot receive an assignment");
        }
        OrganizationRepository.VersionedRole role = repository.findRole(profile.value().roleId()).orElse(null);
        if (role == null) return new ServiceError("ROLE_NOT_FOUND", "profile role is not found");
        Optional<ExecutorRegistry.ExecutorSnapshot> executor = executorRegistry.find(value.executorId());
        if (executor.isEmpty()) return new ServiceError("EXECUTOR_NOT_FOUND", "executor is not registered");
        ExecutorRegistration registration = executor.get().registration();
        if (!registration.isAvailable()) {
            return new ServiceError("EXECUTOR_NOT_ASSIGNABLE", "executor is not available for assignment");
        }
        for (CapabilityRequirement requirement : role.value().capabilityRequirements()) {
            if (!registration.hasCapability(requirement)) {
                return new ServiceError("CAPABILITY_INCOMPATIBLE",
                        "executor does not satisfy the role capability requirement");
            }
        }
        return null;
    }

    private Organization organization(StableId id) {
        return repository.findOrganization(id).map(OrganizationRepository.VersionedOrganization::value)
                .orElseThrow(() -> new IllegalStateException("organization disappeared during command"));
    }

    private AgentProfile profile(StableId id) {
        return repository.findProfile(id).map(OrganizationRepository.VersionedProfile::value)
                .orElseThrow(() -> new IllegalStateException("profile disappeared during command"));
    }

    private EventEnvelope event(ControlPlaneEvent.Type type, Organization organization,
                                AgentProfile profile, ExecutorAssignment assignment,
                                Map<String, String> fields) {
        StableId executorId = assignment == null ? null : assignment.executorId();
        StableId profileId = profile == null ? null : profile.agentProfileId();
        return new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + UUID.randomUUID()), type, 0,
                Instant.ofEpochMilli(now()), "organization-application-service",
                new EventPayload.Data(type.name().toLowerCase(java.util.Locale.ROOT), fields),
                organization.organizationId(), executorId, profileId, null, null, null,
                null, null, null);
    }

    private <T> ServiceResult<T> publish(ServiceResult<T> result, EventEnvelope event) {
        if (event == null) return result;
        DomainEventPublisher.PublishResult published;
        try {
            published = publisher.publish(event);
            if (published == null) {
                published = new DomainEventPublisher.PublishResult(
                        DomainEventPublisher.Outcome.REJECTED, event.eventId(), "publisher_returned_null");
            }
        } catch (RuntimeException failure) {
            published = new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.REJECTED, event.eventId(), "publisher_exception");
        }
        return result.withEventResult(published);
    }

    private long now() {
        long value = clock.millis();
        if (value < 0) throw new IllegalStateException("clock returned a negative timestamp");
        return value;
    }

    private static <T> ServiceResult<T> rejected(OrganizationRepository.RepositoryException failure) {
        Outcome outcome = "VERSION_CONFLICT".equals(failure.code())
                ? Outcome.CONFLICT : "*_NOT_FOUND".equals(failure.code())
                ? Outcome.NOT_FOUND : Outcome.REJECTED;
        if (failure.code().endsWith("_NOT_FOUND")) outcome = Outcome.NOT_FOUND;
        return new ServiceResult<>(outcome, null, new ServiceError(failure.code(), failure.getMessage()), null);
    }

    private static <T> ServiceResult<T> rejected(ServiceError error) {
        Outcome outcome = error.code().endsWith("_NOT_FOUND") ? Outcome.NOT_FOUND : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null, error, null);
    }

    private static <T> ServiceResult<T> rejected(String code, String message) {
        return rejected(new ServiceError(code, message));
    }

    public enum Outcome {
        CREATED,
        UPDATED,
        CONFLICT,
        NOT_FOUND,
        REJECTED
    }

    public record ServiceError(String code, String message) {
        public ServiceError {
            if (code == null || code.isBlank() || !code.matches("[A-Za-z0-9_:-]+")) {
                throw new IllegalArgumentException("error code is invalid");
            }
            message = Objects.requireNonNull(message, "error message must not be null");
        }
    }

    public record ServiceResult<T>(Outcome outcome, T value, ServiceError error,
                                   DomainEventPublisher.PublishResult eventResult) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome, "outcome must not be null");
            if (outcome == Outcome.CREATED || outcome == Outcome.UPDATED) {
                Objects.requireNonNull(value, "successful result needs a value");
            }
        }

        private ServiceResult<T> withEventResult(DomainEventPublisher.PublishResult result) {
            return new ServiceResult<>(outcome, value, error, result);
        }

        private static <T> ServiceResult<T> created(T value) {
            return new ServiceResult<>(Outcome.CREATED, value, null, null);
        }

        private static <T> ServiceResult<T> updated(T value) {
            return new ServiceResult<>(Outcome.UPDATED, value, null, null);
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.UPDATED;
        }
    }
}
