package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorRegistration;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersion;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationVersionStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Application boundary for append-only Organization configuration versions.
 * It never changes the P1 live rows and never starts an Executor.
 */
public final class OrganizationVersionApplicationService {

    private final OrganizationVersionRepository repository;
    private final OrganizationApplicationService organizations;
    private final ExecutorRegistry executors;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object writeLock = new Object();

    public OrganizationVersionApplicationService(SqliteConnectionFactory database,
                                                 OrganizationApplicationService organizations,
                                                 DomainEventPublisher publisher,
                                                 Clock clock) {
        this.repository = new OrganizationVersionRepository(database);
        this.organizations = Objects.requireNonNull(organizations,
                "organization service must not be null");
        this.executors = organizations.executorRegistry();
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public OrganizationVersionApplicationService(SqliteConnectionFactory database,
                                                 OrganizationApplicationService organizations,
                                                 DomainEventPublisher publisher) {
        this(database, organizations, publisher, Clock.systemUTC());
    }

    /** Converts existing P1 normalized rows to one durable published snapshot once. */
    public ServiceResult<OrganizationVersion> ensurePublishedVersion(StableId organizationId) {
        Objects.requireNonNull(organizationId);
        synchronized (writeLock) {
            Optional<OrganizationVersion> existing = repository.findPublished(organizationId);
            if (existing.isPresent()) {
                repository.bindUnversionedRuns(organizationId,
                        existing.get().organizationVersionId());
                return ServiceResult.idempotent(existing.get());
            }
            OrganizationRepository.VersionedOrganization organization =
                    organizations.findOrganization(organizationId).orElse(null);
            if (organization == null) return rejected("ORGANIZATION_NOT_FOUND",
                    "organization is not found");
            OrganizationVersion value = new OrganizationVersion(
                    new StableId("org-version-" + organizationId.value() + "-r1"),
                    organizationId, 1, OrganizationVersionStatus.PUBLISHED, clock.instant(),
                    "legacy-p1-migration", null, currentRoles(organizationId),
                    currentProfiles(organizationId), currentAssignments(organizationId), 0);
            try {
                OrganizationVersion created = repository.insertLegacyPublished(value);
                repository.bindUnversionedRuns(organizationId, created.organizationVersionId());
                return publish(ServiceResult.created(created),
                        event(ControlPlaneEvent.Type.ORGANIZATION_VERSION_PUBLISHED, created,
                                "organization.version.migrated"));
            } catch (OrganizationVersionRepository.RepositoryException failure) {
                Optional<OrganizationVersion> raced = repository.findPublished(organizationId);
                return raced.isPresent() ? ServiceResult.idempotent(raced.get())
                        : rejected(failure.code(), failure.getMessage());
            }
        }
    }

    /** Creates an editable draft from the current published version. */
    public ServiceResult<OrganizationVersion> createDraft(StableId organizationId,
                                                           String createdBy) {
        Objects.requireNonNull(organizationId);
        synchronized (writeLock) {
            ServiceResult<OrganizationVersion> baseline = ensurePublishedVersion(organizationId);
            if (!baseline.accepted()) return baseline;
            if (repository.findDraft(organizationId).isPresent()) {
                return rejected("DRAFT_ALREADY_EXISTS", "organization already has an editable draft");
            }
            OrganizationVersion source = repository.findPublished(organizationId).orElseThrow();
            return createDraftFrom(source.organizationVersionId(), createdBy);
        }
    }

    public ServiceResult<OrganizationVersion> createDraftFrom(StableId sourceVersionId,
                                                               String createdBy) {
        Objects.requireNonNull(sourceVersionId);
        synchronized (writeLock) {
            OrganizationVersion source = repository.find(sourceVersionId).orElse(null);
            if (source == null) return rejected("ORGANIZATION_VERSION_NOT_FOUND",
                    "source organization version is not found");
            if (source.status() != OrganizationVersionStatus.PUBLISHED) {
                return rejected("SOURCE_VERSION_NOT_PUBLISHED",
                        "a draft must be based on a published organization version");
            }
            if (repository.findDraft(source.organizationId()).isPresent()) {
                return rejected("DRAFT_ALREADY_EXISTS", "organization already has an editable draft");
            }
            long revision = repository.latestRevision(source.organizationId()) + 1;
            OrganizationVersion draft = new OrganizationVersion(
                    new StableId("org-version-" + source.organizationId().value()
                            + "-r" + revision + "-" + UUID.randomUUID().toString().substring(0, 8)),
                    source.organizationId(), revision, OrganizationVersionStatus.DRAFT,
                    clock.instant(), createdBy, source.organizationVersionId(), source.roles(),
                    source.profiles(), source.assignments(), 0);
            try {
                OrganizationVersion created = repository.insertDraft(draft);
                return publish(ServiceResult.created(created), event(
                        ControlPlaneEvent.Type.ORGANIZATION_VERSION_DRAFT_CREATED, created,
                        "organization.version.draft_created"));
            } catch (OrganizationVersionRepository.RepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    public ServiceResult<OrganizationVersion> updateDraft(OrganizationVersion draft,
                                                           long expectedVersion) {
        Objects.requireNonNull(draft);
        synchronized (writeLock) {
            if (draft.status() != OrganizationVersionStatus.DRAFT) {
                return rejected("VERSION_NOT_EDITABLE", "published organization versions are immutable");
            }
            Optional<OrganizationVersion> current = repository.find(draft.organizationVersionId());
            if (current.isEmpty()) return rejected("ORGANIZATION_VERSION_NOT_FOUND",
                    "organization version is not found");
            ServiceError validation = validateSnapshot(draft);
            if (validation != null) return rejected(validation.code(), validation.message());
            try {
                OrganizationVersion updated = repository.updateDraft(draft, expectedVersion);
                return publish(ServiceResult.updated(updated), event(
                        ControlPlaneEvent.Type.ORGANIZATION_VERSION_UPDATED, updated,
                        "organization.version.updated"));
            } catch (OrganizationVersionRepository.RepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    public ServiceResult<OrganizationVersion> publish(StableId organizationVersionId,
                                                       long expectedVersion) {
        Objects.requireNonNull(organizationVersionId);
        synchronized (writeLock) {
            OrganizationVersion current = repository.find(organizationVersionId).orElse(null);
            if (current == null) return rejected("ORGANIZATION_VERSION_NOT_FOUND",
                    "organization version is not found");
            if (current.status() == OrganizationVersionStatus.PUBLISHED) {
                return ServiceResult.idempotent(current);
            }
            ServiceError validation = validateSnapshot(current);
            if (validation != null) return rejected(validation.code(), validation.message());
            try {
                OrganizationVersion published = repository.publishDraft(
                        organizationVersionId, expectedVersion);
                return publish(ServiceResult.published(published), event(
                        ControlPlaneEvent.Type.ORGANIZATION_VERSION_PUBLISHED, published,
                        "organization.version.published"));
            } catch (OrganizationVersionRepository.RepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    public Optional<OrganizationVersion> find(StableId organizationVersionId) {
        return repository.find(organizationVersionId);
    }

    public Optional<OrganizationVersion> findPublished(StableId organizationId) {
        return repository.findPublished(organizationId);
    }

    public List<OrganizationVersion> findAll(StableId organizationId) {
        return repository.findAll(organizationId);
    }

    /**
     * Returns a redacted, stable-ID-only diff suitable for review screens.
     * The comparison is limited to the immutable snapshot and never exposes
     * profile instructions or other configuration contents.
     */
    public ServiceResult<OrganizationVersionDiff> diff(StableId fromVersionId,
                                                        StableId toVersionId) {
        Objects.requireNonNull(fromVersionId);
        Objects.requireNonNull(toVersionId);
        OrganizationVersion from = repository.find(fromVersionId).orElse(null);
        OrganizationVersion to = repository.find(toVersionId).orElse(null);
        if (from == null || to == null) {
            return rejected("ORGANIZATION_VERSION_NOT_FOUND",
                    "both organization versions are required for a diff");
        }
        if (!from.organizationId().equals(to.organizationId())) {
            return rejected("ORGANIZATION_SCOPE_MISMATCH",
                    "organization versions must belong to the same organization");
        }
        return ServiceResult.diff(new OrganizationVersionDiff(from.organizationVersionId(),
                to.organizationVersionId(),
                change(from.roles(), to.roles(), RoleDefinition::roleId),
                change(from.profiles(), to.profiles(), AgentProfile::agentProfileId),
                change(from.assignments(), to.assignments(), ExecutorAssignment::assignmentId)));
    }

    private ServiceError validateSnapshot(OrganizationVersion value) {
        OrganizationRepository.VersionedOrganization organization =
                organizations.findOrganization(value.organizationId()).orElse(null);
        if (organization == null) return new ServiceError("ORGANIZATION_NOT_FOUND",
                "organization is not found");
        if (organization.value().status() == com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus.ARCHIVED) {
            return new ServiceError("ORGANIZATION_ARCHIVED", "archived organization cannot be published");
        }

        Map<StableId, RoleDefinition> roles = new HashMap<>();
        for (RoleDefinition role : value.roles()) {
            if (roles.put(role.roleId(), role) != null) {
                return new ServiceError("ROLE_DUPLICATE", "organization version contains duplicate role");
            }
        }
        Map<StableId, AgentProfile> profiles = new HashMap<>();
        for (AgentProfile profile : value.profiles()) {
            if (!roles.containsKey(profile.roleId())) {
                return new ServiceError("PROFILE_ROLE_NOT_FOUND", "profile references a role outside the version");
            }
            if (profiles.put(profile.agentProfileId(), profile) != null) {
                return new ServiceError("PROFILE_DUPLICATE", "organization version contains duplicate profile");
            }
        }
        Map<StableId, Set<Integer>> priorities = new HashMap<>();
        for (ExecutorAssignment assignment : value.assignments()) {
            AgentProfile profile = profiles.get(assignment.agentProfileId());
            if (profile == null) return new ServiceError("ASSIGNMENT_PROFILE_NOT_FOUND",
                    "assignment references a profile outside the version");
            if (!priorities.computeIfAbsent(profile.agentProfileId(), ignored -> new HashSet<>())
                    .add(assignment.priority())) {
                return new ServiceError("ASSIGNMENT_PRIORITY_CONFLICT",
                        "a profile cannot have two assignments with the same priority");
            }
            Optional<ExecutorRegistry.ExecutorSnapshot> executor = executors.find(assignment.executorId());
            if (executor.isEmpty()) return new ServiceError("EXECUTOR_NOT_FOUND",
                    "assignment references an unknown executor");
            ExecutorRegistration registration = executor.get().registration();
            RoleDefinition role = roles.get(profile.roleId());
            for (CapabilityRequirement requirement : role.capabilityRequirements()) {
                if (!registration.hasCapability(requirement)) {
                    return new ServiceError("CAPABILITY_INCOMPATIBLE",
                            "assignment executor does not satisfy the profile role");
                }
            }
        }
        for (AgentProfile profile : value.profiles()) {
            if (profile.active() && !priorities.containsKey(profile.agentProfileId())) {
                return new ServiceError("ASSIGNMENT_REQUIRED",
                        "every active profile needs a primary or backup assignment");
            }
            if (profile.active() && !priorities.get(profile.agentProfileId()).contains(0)) {
                return new ServiceError("PRIMARY_ASSIGNMENT_REQUIRED",
                        "every active profile needs a priority 0 primary assignment");
            }
        }
        return null;
    }

    private static <T> OrganizationVersionDiff.Change change(List<T> from, List<T> to,
                                                              Function<T, StableId> id) {
        Map<StableId, T> before = new HashMap<>();
        from.forEach(value -> before.put(id.apply(value), value));
        Map<StableId, T> after = new HashMap<>();
        to.forEach(value -> after.put(id.apply(value), value));

        List<StableId> added = new ArrayList<>();
        List<StableId> removed = new ArrayList<>();
        List<StableId> changed = new ArrayList<>();
        after.forEach((key, value) -> {
            if (!before.containsKey(key)) added.add(key);
            else if (!Objects.equals(before.get(key), value)) changed.add(key);
        });
        before.keySet().forEach(key -> {
            if (!after.containsKey(key)) removed.add(key);
        });
        Comparator<StableId> stableIdOrder = Comparator.comparing(StableId::value);
        added.sort(stableIdOrder);
        removed.sort(stableIdOrder);
        changed.sort(stableIdOrder);
        return new OrganizationVersionDiff.Change(added, removed, changed);
    }

    private List<RoleDefinition> currentRoles(StableId organizationId) {
        return organizations.findRoles(organizationId).stream()
                .map(OrganizationRepository.VersionedRole::value).toList();
    }

    private List<AgentProfile> currentProfiles(StableId organizationId) {
        return organizations.findProfiles(organizationId).stream()
                .map(OrganizationRepository.VersionedProfile::value).toList();
    }

    private List<ExecutorAssignment> currentAssignments(StableId organizationId) {
        return organizations.findAssignments(organizationId).stream()
                .map(OrganizationRepository.VersionedAssignment::value).toList();
    }

    private EventEnvelope event(ControlPlaneEvent.Type type, OrganizationVersion value,
                                String kind) {
        return new EventEnvelope(com.ouisani.aios.core.controlplane.domain.common.SchemaVersion.V1_0,
                new StableId("event-" + UUID.randomUUID()), type, 0, clock.instant(),
                "organization-version-service", new EventPayload.Data(kind, Map.of(
                        "organizationVersionId", value.organizationVersionId().value(),
                        "revision", Long.toString(value.revision()),
                        "status", value.status().name())), value.organizationId(), null,
                null, null, null, null, null, null, null);
    }

    private <T> ServiceResult<T> publish(ServiceResult<T> result, EventEnvelope event) {
        try {
            DomainEventPublisher.PublishResult published = publisher.publish(event);
            return result.withEventResult(published);
        } catch (RuntimeException failure) {
            return result.withEventResult(new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.REJECTED, event.eventId(), "publisher_exception"));
        }
    }

    private static <T> ServiceResult<T> rejected(String code, String message) {
        Outcome outcome = code.contains("NOT_FOUND") ? Outcome.NOT_FOUND
                : code.contains("CONFLICT") || code.contains("VERSION") ? Outcome.CONFLICT
                : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null, new ServiceError(code, message), null);
    }

    private static ServiceError validationError(String code, String message) {
        return new ServiceError(code, message);
    }

    private static <T> ServiceResult<T> rejected(ServiceError error) {
        return rejected(error.code(), error.message());
    }

    public enum Outcome { CREATED, UPDATED, PUBLISHED, IDEMPOTENT, DIFF, CONFLICT, NOT_FOUND, REJECTED }

    public record ServiceError(String code, String message) {
        public ServiceError {
            code = Objects.requireNonNull(code);
            message = Objects.requireNonNull(message);
        }
    }

    public record ServiceResult<T>(Outcome outcome, T value, ServiceError error,
                                   DomainEventPublisher.PublishResult eventResult) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.PUBLISHED || outcome == Outcome.IDEMPOTENT
                    || outcome == Outcome.DIFF)
                    && value == null) throw new IllegalArgumentException("accepted result needs a value");
        }

        static <T> ServiceResult<T> created(T value) {
            return new ServiceResult<>(Outcome.CREATED, value, null, null);
        }

        static <T> ServiceResult<T> updated(T value) {
            return new ServiceResult<>(Outcome.UPDATED, value, null, null);
        }

        static <T> ServiceResult<T> published(T value) {
            return new ServiceResult<>(Outcome.PUBLISHED, value, null, null);
        }

        static <T> ServiceResult<T> idempotent(T value) {
            return new ServiceResult<>(Outcome.IDEMPOTENT, value, null, null);
        }

        static <T> ServiceResult<T> diff(T value) {
            return new ServiceResult<>(Outcome.DIFF, value, null, null);
        }

        private ServiceResult<T> withEventResult(DomainEventPublisher.PublishResult result) {
            return new ServiceResult<>(outcome, value, error, result);
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.PUBLISHED || outcome == Outcome.IDEMPOTENT;
        }
    }
}
