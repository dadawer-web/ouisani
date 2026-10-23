package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Application boundary for ResourceSpace and short-lived policy leases.
 *
 * <p>A connector never decides whether a caller is allowed to access a
 * resource.  This service first proves the organization, resource, policy and
 * binding relationship, then issues a bounded lease tied to a Run.  A missing
 * relationship is a rejection, not an implicit allow.</p>
 */
public final class ResourceSpaceApplicationService {

    private static final Duration MAX_LEASE = Duration.ofHours(1);

    private final ResourceSpaceRepository repository;
    private final OrganizationApplicationService organizations;
    private final Clock clock;
    private final Object writeLock = new Object();

    public ResourceSpaceApplicationService(SqliteConnectionFactory database,
                                           OrganizationApplicationService organizations) {
        this(database, organizations, Clock.systemUTC());
    }

    public ResourceSpaceApplicationService(SqliteConnectionFactory database,
                                           OrganizationApplicationService organizations,
                                           Clock clock) {
        this.repository = new ResourceSpaceRepository(
                Objects.requireNonNull(database, "SQLite database must not be null"));
        this.organizations = Objects.requireNonNull(organizations,
                "organization service must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public ServiceResult<ResourceSpaceRepository.VersionedResourceSpace> createResourceSpace(
            ResourceSpace value) {
        Objects.requireNonNull(value, "resource space must not be null");
        synchronized (writeLock) {
            ServiceError organizationError = activeOrganization(value.organizationId());
            if (organizationError != null) return rejected(organizationError);
            try {
                return created(repository.insertResourceSpace(value, now().toEpochMilli()));
            } catch (ResourceSpaceRepository.ResourceRepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public ServiceResult<ResourceSpaceRepository.VersionedPolicySet> createPolicySet(
            PolicySet value) {
        Objects.requireNonNull(value, "policy set must not be null");
        synchronized (writeLock) {
            ServiceError validation = validatePolicySetLocked(value);
            if (validation != null) return rejected(validation);
            try {
                return created(repository.insertPolicySet(value, now().toEpochMilli()));
            } catch (ResourceSpaceRepository.ResourceRepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    /**
     * Read-only validation used by canonical-first policy commands.  It must
     * run before a PolicyVersion is imported so a rejected legacy projection
     * cannot leave an unprojected canonical fact behind.
     */
    public ServiceError validatePolicySet(PolicySet value) {
        Objects.requireNonNull(value, "policy set must not be null");
        synchronized (writeLock) {
            return validatePolicySetLocked(value);
        }
    }

    private ServiceError validatePolicySetLocked(PolicySet value) {
        ServiceError organizationError = activeOrganization(value.organizationId());
        if (organizationError != null) return organizationError;
        for (StableId resourceId : value.resourceSpaceIds()) {
            ResourceSpace resource = repository.findResourceSpace(resourceId)
                    .map(ResourceSpaceRepository.VersionedResourceSpace::value).orElse(null);
            if (resource == null) {
                return new ServiceError("RESOURCE_SPACE_NOT_FOUND",
                        "policy references an unknown resource space");
            }
            if (!resource.organizationId().equals(value.organizationId())) {
                return new ServiceError("RESOURCE_ORGANIZATION_MISMATCH",
                        "policy resource belongs to another organization");
            }
        }
        return null;
    }

    public ServiceResult<PolicyBinding> bindPolicy(PolicyBinding value) {
        Objects.requireNonNull(value, "policy binding must not be null");
        synchronized (writeLock) {
            ServiceError validation = validatePolicyBindingLocked(value);
            if (validation != null) return rejected(validation);
            try {
                return created(repository.insertBinding(value, now().toEpochMilli()));
            } catch (ResourceSpaceRepository.ResourceRepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    /** Read-only scope validation for canonical-first binding commands. */
    public ServiceError validatePolicyBinding(PolicyBinding value) {
        Objects.requireNonNull(value, "policy binding must not be null");
        synchronized (writeLock) {
            return validatePolicyBindingLocked(value);
        }
    }

    private ServiceError validatePolicyBindingLocked(PolicyBinding value) {
        ServiceError organizationError = activeOrganization(value.organizationId());
        if (organizationError != null) return organizationError;
        ResourceSpaceRepository.VersionedPolicySet policy = repository
                .findPolicySet(value.policySet()).orElse(null);
        if (policy == null) return new ServiceError("POLICY_SET_NOT_FOUND",
                "policy set is not found");
        if (!policy.value().organizationId().equals(value.organizationId())) {
            return new ServiceError("POLICY_ORGANIZATION_MISMATCH",
                    "policy belongs to another organization");
        }
        if (value.agentProfileId() != null) {
            OrganizationRepository.VersionedProfile profile =
                    organizations.findProfile(value.agentProfileId()).orElse(null);
            if (profile == null) return new ServiceError("AGENT_PROFILE_NOT_FOUND",
                    "agent profile is not found");
            if (!profile.value().organizationId().equals(value.organizationId())) {
                return new ServiceError("PROFILE_ORGANIZATION_MISMATCH",
                        "profile belongs to another organization");
            }
        }
        return null;
    }

    /** Issues an ALLOW lease only after all four control-plane boundaries match. */
    public ServiceResult<PolicyLease> issueLease(LeaseRequest request) {
        Objects.requireNonNull(request, "lease request must not be null");
        synchronized (writeLock) {
            ServiceError organizationError = activeOrganization(request.organizationId());
            if (organizationError != null) return rejected(organizationError);

            ResourceSpace resource = repository.findResourceSpace(request.resourceSpaceId())
                    .map(ResourceSpaceRepository.VersionedResourceSpace::value).orElse(null);
            if (resource == null) return rejected("RESOURCE_SPACE_NOT_FOUND",
                    "resource space is not found");
            if (!resource.organizationId().equals(request.organizationId())) {
                return rejected("RESOURCE_ORGANIZATION_MISMATCH",
                        "resource belongs to another organization");
            }

            ResourceSpaceRepository.VersionedPolicySet policy = repository
                    .findPolicySet(request.policySet()).orElse(null);
            if (policy == null) return rejected("POLICY_SET_NOT_FOUND", "policy set is not found");
            if (!policy.value().organizationId().equals(request.organizationId())) {
                return rejected("POLICY_ORGANIZATION_MISMATCH",
                        "policy belongs to another organization");
            }
            if (!policy.value().allows(request.resourceSpaceId(), request.operation())) {
                return rejected("POLICY_OPERATION_DENIED",
                        "policy does not allow this resource operation");
            }

            PolicyBinding binding = repository.findBinding(request.bindingId()).orElse(null);
            if (binding == null) return rejected("POLICY_BINDING_NOT_FOUND",
                    "policy binding is not found");
            ServiceError bindingError = validateBinding(binding, request);
            if (bindingError != null) return rejected(bindingError);

            Instant issuedAt = now();
            Instant expiresAt;
            try {
                expiresAt = issuedAt.plus(request.ttl());
            } catch (DateTimeException | ArithmeticException failure) {
                return rejected("LEASE_TTL_INVALID", "lease TTL cannot be represented");
            }
            PolicyLease lease = new PolicyLease(request.leaseId(), request.organizationId(),
                    request.runId(), request.resourceSpaceRef(), request.policySet(),
                    Set.of(request.operation()), issuedAt, expiresAt,
                    com.ouisani.aios.core.controlplane.domain.resource.PolicyDecision.ALLOW);
            try {
                return issued(repository.insertLease(lease));
            } catch (ResourceSpaceRepository.ResourceRepositoryException failure) {
                return rejected(failure);
            }
        }
    }

    public Optional<ResourceSpaceRepository.VersionedResourceSpace> findResourceSpace(StableId id) {
        return repository.findResourceSpace(id);
    }

    public java.util.List<ResourceSpaceRepository.VersionedResourceSpace> findResourceSpaces(
            StableId organizationId) {
        return repository.findResourceSpaces(organizationId);
    }

    public Optional<ResourceSpaceRepository.VersionedPolicySet> findPolicySet(PolicySetRef ref) {
        return repository.findPolicySet(ref);
    }

    public java.util.List<ResourceSpaceRepository.VersionedPolicySet> findPolicySets(
            StableId organizationId) {
        return repository.findPolicySets(organizationId);
    }

    public Optional<PolicyBinding> findBinding(StableId id) {
        return repository.findBinding(id);
    }

    public Optional<PolicyLease> findLease(StableId id) {
        return repository.findLease(id);
    }

    private ServiceError activeOrganization(StableId organizationId) {
        OrganizationRepository.VersionedOrganization organization =
                organizations.findOrganization(organizationId).orElse(null);
        if (organization == null) return new ServiceError("ORGANIZATION_NOT_FOUND",
                "organization is not found");
        if (organization.value().status() != OrganizationStatus.ACTIVE) {
            return new ServiceError("ORGANIZATION_NOT_ACTIVE",
                    "organization is not active");
        }
        return null;
    }

    private ServiceError validateBinding(PolicyBinding binding, LeaseRequest request) {
        if (!binding.organizationId().equals(request.organizationId())) {
            return new ServiceError("BINDING_ORGANIZATION_MISMATCH",
                    "policy binding belongs to another organization");
        }
        if (!binding.policySet().equals(request.policySet())) {
            return new ServiceError("BINDING_POLICY_MISMATCH",
                    "policy binding does not select the requested policy");
        }
        if (binding.agentProfileId() != null
                && !binding.agentProfileId().equals(request.agentProfileId())) {
            return new ServiceError("BINDING_PROFILE_MISMATCH",
                    "policy binding is scoped to another profile");
        }
        if (binding.missionId() != null && !binding.missionId().equals(request.missionId())) {
            return new ServiceError("BINDING_MISSION_MISMATCH",
                    "policy binding is scoped to another mission");
        }
        return null;
    }

    private Instant now() {
        Instant value = clock.instant();
        if (value.isBefore(Instant.EPOCH)) throw new IllegalStateException("clock returned a negative timestamp");
        return value;
    }

    private static <T> ServiceResult<T> created(T value) {
        return new ServiceResult<>(Outcome.CREATED, value, null);
    }

    private static <T> ServiceResult<T> issued(T value) {
        return new ServiceResult<>(Outcome.ISSUED, value, null);
    }

    private static <T> ServiceResult<T> rejected(ResourceSpaceRepository.ResourceRepositoryException failure) {
        Outcome outcome = failure.code().endsWith("_NOT_FOUND")
                ? Outcome.NOT_FOUND : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null,
                new ServiceError(failure.code(), failure.getMessage()));
    }

    private static <T> ServiceResult<T> rejected(ServiceError error) {
        Outcome outcome = error.code().endsWith("_NOT_FOUND")
                ? Outcome.NOT_FOUND : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null, error);
    }

    private static <T> ServiceResult<T> rejected(String code, String message) {
        return rejected(new ServiceError(code, message));
    }

    public enum Outcome {
        CREATED,
        ISSUED,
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

    public record ServiceResult<T>(Outcome outcome, T value, ServiceError error) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome, "outcome must not be null");
            if ((outcome == Outcome.CREATED || outcome == Outcome.ISSUED)
                    && value == null) {
                throw new IllegalArgumentException("accepted result needs a value");
            }
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.ISSUED;
        }
    }

    public record LeaseRequest(
            StableId leaseId,
            StableId organizationId,
            StableId runId,
            StableId resourceSpaceId,
            PolicySetRef policySet,
            StableId bindingId,
            StableId agentProfileId,
            StableId missionId,
            String operation,
            Duration ttl
    ) {
        public LeaseRequest {
            leaseId = Objects.requireNonNull(leaseId, "lease id must not be null");
            organizationId = Objects.requireNonNull(organizationId,
                    "organization id must not be null");
            runId = Objects.requireNonNull(runId, "run id must not be null");
            resourceSpaceId = Objects.requireNonNull(resourceSpaceId,
                    "resource space id must not be null");
            policySet = Objects.requireNonNull(policySet, "policy set must not be null");
            bindingId = Objects.requireNonNull(bindingId, "binding id must not be null");
            operation = Objects.requireNonNull(operation, "lease operation must not be null");
            if (operation.isBlank() || !operation.equals(operation.trim())) {
                throw new IllegalArgumentException("lease operation is invalid");
            }
            ttl = Objects.requireNonNull(ttl, "lease TTL must not be null");
            if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(MAX_LEASE) > 0) {
                throw new IllegalArgumentException("lease TTL must be positive and at most one hour");
            }
        }

        public ResourceSpaceRef resourceSpaceRef() {
            return new ResourceSpaceRef(resourceSpaceId);
        }
    }
}
