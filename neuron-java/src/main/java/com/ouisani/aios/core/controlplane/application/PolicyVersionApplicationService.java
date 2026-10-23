package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyAction;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyDecisionEngine;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEffect;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyEvaluation;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyRule;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersion;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionDiff;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyVersionStatus;
import com.ouisani.aios.core.controlplane.domain.resource.RunPolicyVersionBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Application boundary for immutable PolicyVersion publication and simulation. */
public final class PolicyVersionApplicationService {

    private final SqliteConnectionFactory database;
    private final PolicyVersionRepository repository;
    private final ResourceSpaceRepository projectionRepository;
    private final OrganizationRepository organizations;
    private final PolicyProjectionWriter projectionWriter;
    private final PolicyBindingProjectionWriter bindingProjectionWriter;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object writeLock = new Object();

    public PolicyVersionApplicationService(SqliteConnectionFactory database,
                                           DomainEventPublisher publisher,
                                           Clock clock) {
        this(database, publisher, clock, null, null);
    }

    PolicyVersionApplicationService(SqliteConnectionFactory database,
                                    DomainEventPublisher publisher,
                                    Clock clock,
                                    PolicyProjectionWriter projectionWriter) {
        this(database, publisher, clock, projectionWriter, null);
    }

    PolicyVersionApplicationService(SqliteConnectionFactory database,
                                    DomainEventPublisher publisher,
                                    Clock clock,
                                    PolicyProjectionWriter projectionWriter,
                                    PolicyBindingProjectionWriter bindingProjectionWriter) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.repository = new PolicyVersionRepository(this.database);
        this.projectionRepository = new ResourceSpaceRepository(this.database);
        this.organizations = new OrganizationRepository(this.database);
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.projectionWriter = projectionWriter == null
                ? this.projectionRepository::insertPolicySet : projectionWriter;
        this.bindingProjectionWriter = bindingProjectionWriter == null
                ? this.projectionRepository::insertBinding : bindingProjectionWriter;
    }

    public PolicyVersionApplicationService(SqliteConnectionFactory database,
                                           DomainEventPublisher publisher) {
        this(database, publisher, Clock.systemUTC());
    }

    /** Creates the first editable version from an explicit deny-all baseline. */
    public ServiceResult<PolicyVersion> createDraft(StableId organizationId,
                                                     StableId policySetId,
                                                     String createdBy,
                                                     String effectiveScope,
                                                     List<PolicyRule> rules) {
        Objects.requireNonNull(organizationId, "policy organization must not be null");
        Objects.requireNonNull(policySetId, "policy set id must not be null");
        synchronized (writeLock) {
            if (repository.findDraft(organizationId, policySetId).isPresent()) {
                return rejected("POLICY_DRAFT_ALREADY_EXISTS", "policy already has a draft");
            }
            long nextVersion = repository.latestVersion(organizationId, policySetId) + 1;
            PolicyVersion value = new PolicyVersion(new PolicySetRef(policySetId, nextVersion),
                    organizationId, PolicyVersionStatus.DRAFT, clock.instant(), createdBy,
                    null, rules, "", effectiveScope, 0);
            return insertDraft(value, ControlPlaneEvent.Type.POLICY_VERSION_DRAFT_CREATED,
                    "policy.version.draft_created");
        }
    }

    /** Alias with an explicit name for callers creating a new PolicySet. */
    public ServiceResult<PolicyVersion> createInitialDraft(StableId organizationId,
                                                             StableId policySetId,
                                                             String createdBy,
                                                             String effectiveScope,
                                                             List<PolicyRule> rules) {
        return createDraft(organizationId, policySetId, createdBy, effectiveScope, rules);
    }

    /**
     * Imports one immutable P1 PolicySet into the canonical PolicyVersion
     * lifecycle.  This is intentionally an explicit legacy adapter: the old
     * table remains readable, but a real server composition cannot start a
     * Run from it without a durable canonical version and binding.
     */
    public ServiceResult<PolicyVersion> importLegacyPolicy(PolicySet legacy,
                                                            String migrationOperator) {
        Objects.requireNonNull(legacy, "legacy policy must not be null");
        String operator = migrationOperator == null || migrationOperator.isBlank()
                ? "legacy-p1-migration" : migrationOperator.trim();
        synchronized (writeLock) {
            Optional<PolicyVersion> existing = repository.findPublished(legacy.organizationId(),
                    legacy.policySet().policySetId());
            List<PolicyRule> expectedRules = legacyRulesForImport(legacy);
            if (existing.isPresent()) {
                if (!existing.get().policySet().equals(legacy.policySet())) {
                    return rejected("POLICY_VERSION_CONFLICT",
                            "canonical policy version does not match the requested legacy version");
                }
                if (!existing.get().organizationId().equals(legacy.organizationId())
                        || !existing.get().rules().equals(expectedRules)) {
                    return rejected("POLICY_IMPORT_CONFLICT",
                            "canonical policy already exists with different contents");
                }
                return ServiceResult.idempotent(existing.get());
            }

            long nextVersion = repository.latestVersion(legacy.organizationId(),
                    legacy.policySet().policySetId()) + 1;
            if (legacy.policySet().version() != nextVersion) {
                return rejected("POLICY_VERSION_CONFLICT",
                        "legacy policy version is not the next canonical version");
            }
            ServiceResult<PolicyVersion> draft = createDraft(legacy.organizationId(),
                    legacy.policySet().policySetId(), operator,
                    "legacy-policy:" + legacy.policySet().policySetId().value(), expectedRules);
            if (!draft.accepted()) return draft;
            return publish(draft.value().policySet(), draft.value().lockVersion(), true, operator);
        }
    }

    /**
     * Imports a P1 PolicySet and its compatibility projection in one SQLite
     * transaction.  No caller can observe a canonical-only or projection-only
     * state, and an injected projection failure causes the whole transaction
     * to roll back.
     */
    public CanonicalProjectionResult importLegacyPolicyWithProjection(
            PolicySet legacy, String migrationOperator) {
        Objects.requireNonNull(legacy, "legacy policy must not be null");
        String operator = migrationOperator == null || migrationOperator.isBlank()
                ? "legacy-p1-migration" : migrationOperator.trim();
        if (operator.isBlank() || !operator.equals(operator.trim())) {
            return CanonicalProjectionResult.rejected("POLICY_IMPORT_OPERATOR_INVALID",
                    "policy import operator is invalid");
        }
        synchronized (writeLock) {
            Instant importedAt = now();
            try {
                CanonicalProjectionResult result = SqliteTransaction.execute(database,
                        connection -> importLegacyPolicyWithProjection(connection, legacy,
                                operator, importedAt));
                if (!result.accepted() || !result.created()) return result;
                try {
                    return result.withEventResult(publisher.publish(event(
                            ControlPlaneEvent.Type.POLICY_VERSION_PUBLISHED,
                            result.canonical(), "policy.version.published",
                            Map.of("operator", operator, "projection", "p1"))));
                } catch (RuntimeException failure) {
                    return result.withEventResult(new DomainEventPublisher.PublishResult(
                            DomainEventPublisher.Outcome.REJECTED,
                            new StableId("event-policy-projection-publish-failed"),
                            "publisher_exception"));
                }
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return CanonicalProjectionResult.rejected(failure.code(), failure.getMessage());
            } catch (ResourceSpaceRepository.ResourceRepositoryException failure) {
                return CanonicalProjectionResult.rejected(failure.code(), failure.getMessage());
            } catch (RuntimeException failure) {
                return CanonicalProjectionResult.rejected("POLICY_CANONICAL_PROJECTION_FAILED",
                        "canonical policy and compatibility projection were rolled back");
            }
        }
    }

    private CanonicalProjectionResult importLegacyPolicyWithProjection(Connection connection,
                                                                         PolicySet legacy,
                                                                         String operator,
                                                                         Instant importedAt)
            throws SQLException {
        OrganizationRepository.VersionedOrganization organization = organizations
                .findOrganization(legacy.organizationId()).orElse(null);
        if (organization == null) {
            return CanonicalProjectionResult.rejected("ORGANIZATION_NOT_FOUND",
                    "policy organization is not found");
        }
        if (organization.value().status()
                != com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus.ACTIVE) {
            return CanonicalProjectionResult.rejected("ORGANIZATION_NOT_ACTIVE",
                    "policy organization is not active");
        }
        for (StableId resourceId : legacy.resourceSpaceIds()) {
            ResourceSpaceRepository.VersionedResourceSpace storedResource =
                    ResourceSpaceRepository.findResource(connection, resourceId);
            ResourceSpace resource = storedResource == null ? null : storedResource.value();
            if (resource == null) {
                return CanonicalProjectionResult.rejected("RESOURCE_SPACE_NOT_FOUND",
                        "policy references an unknown resource space");
            }
            if (!resource.organizationId().equals(legacy.organizationId())) {
                return CanonicalProjectionResult.rejected("RESOURCE_ORGANIZATION_MISMATCH",
                        "policy resource belongs to another organization");
            }
        }

        ResourceSpaceRepository.VersionedPolicySet existingProjection =
                ResourceSpaceRepository.findPolicy(connection, legacy.policySet());
        if (existingProjection != null && !existingProjection.value().equals(legacy)) {
            return CanonicalProjectionResult.rejected("POLICY_SET_PROJECTION_CONFLICT",
                    "legacy policy projection differs from the requested policy");
        }

        PolicyVersionRepository.LegacyImportResult imported = repository.importLegacyPolicy(
                connection, legacy, operator, importedAt);
        if (!imported.accepted()) {
            return CanonicalProjectionResult.rejected(imported.code(), imported.message());
        }
        ResourceSpaceRepository.VersionedPolicySet projection = existingProjection;
        if (projection == null) {
            projection = projectionWriter.insert(connection, legacy,
                    importedAt.toEpochMilli());
        }
        return CanonicalProjectionResult.accepted(
                imported.created() ? Outcome.PUBLISHED : Outcome.IDEMPOTENT,
                imported.value(), projection, imported.created());
    }

    static List<PolicyRule> legacyRulesForImport(PolicySet legacy) {
        List<PolicyRule> rules = new ArrayList<>();
        List<StableId> spaces = legacy.resourceSpaceIds().stream()
                .sorted(Comparator.comparing(StableId::value)).toList();
        List<String> operations = legacy.allowedOperations().stream().sorted().toList();
        int priority = 0;
        for (StableId space : spaces) {
            for (String operation : operations) {
                String digest = shortDigest(space.value() + "|" + operation);
                rules.add(new PolicyRule(new StableId("legacy-rule-" + digest), "*",
                        legacyCapability(operation), "resource-space:" + space.value(),
                        "always", PolicyEffect.ALLOW,
                        com.ouisani.aios.core.controlplane.domain.resource.PolicyRisk.MEDIUM,
                        null, Duration.ofHours(1), priority++));
            }
        }
        return List.copyOf(rules);
    }

    private static List<PolicyRule> legacyRules(PolicySet legacy) {
        return legacyRulesForImport(legacy);
    }

    private static StableId legacyCapability(String operation) {
        String normalized = operation == null ? "" : operation.trim();
        if (!normalized.isEmpty() && normalized.length() <= 100
                && normalized.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*")) {
            return new StableId(normalized);
        }
        return new StableId("legacy-cap-" + shortDigest(normalized));
    }

    private static String shortDigest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 12; i++) hex.append(String.format("%02x", bytes[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required for policy migration", impossible);
        }
    }

    /** Creates a new draft by copying one published version. */
    public ServiceResult<PolicyVersion> createDraftFrom(PolicySetRef sourceVersion,
                                                         String createdBy) {
        Objects.requireNonNull(sourceVersion, "source policy version must not be null");
        synchronized (writeLock) {
            PolicyVersion source = repository.find(sourceVersion).orElse(null);
            if (source == null) return rejected("POLICY_VERSION_NOT_FOUND",
                    "source policy version is not found");
            if (!source.published()) return rejected("SOURCE_POLICY_NOT_PUBLISHED",
                    "a draft must be based on a published policy version");
            if (repository.findDraft(source.organizationId(), sourceVersion.policySetId()).isPresent()) {
                return rejected("POLICY_DRAFT_ALREADY_EXISTS", "policy already has a draft");
            }
            long nextVersion = repository.latestVersion(source.organizationId(),
                    sourceVersion.policySetId()) + 1;
            PolicyVersion draft = new PolicyVersion(
                    new PolicySetRef(sourceVersion.policySetId(), nextVersion),
                    source.organizationId(), PolicyVersionStatus.DRAFT, clock.instant(), createdBy,
                    sourceVersion, source.rules(), "", source.effectiveScope(), 0);
            return insertDraft(draft, ControlPlaneEvent.Type.POLICY_VERSION_DRAFT_CREATED,
                    "policy.version.draft_created");
        }
    }

    public ServiceResult<PolicyVersion> updateDraft(PolicyVersion draft,
                                                      long expectedLockVersion) {
        Objects.requireNonNull(draft, "policy draft must not be null");
        synchronized (writeLock) {
            PolicyVersion current = repository.find(draft.policySet()).orElse(null);
            if (current == null) return rejected("POLICY_VERSION_NOT_FOUND",
                    "policy version is not found");
            if (current.status() != PolicyVersionStatus.DRAFT || draft.status() != PolicyVersionStatus.DRAFT) {
                return rejected("POLICY_VERSION_NOT_EDITABLE",
                        "published and retired policy versions are immutable");
            }
            if (!current.organizationId().equals(draft.organizationId())) {
                return rejected("POLICY_ORGANIZATION_MISMATCH",
                        "policy draft belongs to another organization");
            }
            try {
                PolicyVersion updated = repository.updateDraft(draft, expectedLockVersion);
                return publishResult(ServiceResult.updated(updated), event(
                        ControlPlaneEvent.Type.POLICY_VERSION_UPDATED, updated,
                        "policy.version.updated", Map.of("operator", draft.createdBy())));
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    /** Publishes one draft; high-risk scope expansion requires explicit confirmation. */
    public ServiceResult<PolicyVersion> publish(PolicySetRef policySet,
                                                 long expectedLockVersion,
                                                 boolean confirmHighRiskExpansion) {
        PolicyVersion current = repository.find(policySet).orElse(null);
        return publish(policySet, expectedLockVersion, confirmHighRiskExpansion,
                current == null ? null : current.createdBy());
    }

    /** Publication variant with an explicit operator for audit and review. */
    public ServiceResult<PolicyVersion> publish(PolicySetRef policySet,
                                                 long expectedLockVersion,
                                                 boolean confirmHighRiskExpansion,
                                                 String publishedBy) {
        Objects.requireNonNull(policySet, "policy version ref must not be null");
        synchronized (writeLock) {
            PolicyVersion current = repository.find(policySet).orElse(null);
            if (current == null) return rejected("POLICY_VERSION_NOT_FOUND",
                    "policy version is not found");
            if (publishedBy == null || publishedBy.isBlank()) {
                return rejected("POLICY_PUBLISH_OPERATOR_REQUIRED",
                        "policy publication operator is required");
            }
            if (current.status() == PolicyVersionStatus.PUBLISHED) {
                return ServiceResult.idempotent(current);
            }
            if (current.status() != PolicyVersionStatus.DRAFT) {
                return rejected("POLICY_VERSION_NOT_EDITABLE", "only a draft can be published");
            }
            PolicyVersionDiff diff;
            try {
                diff = diffForPublication(current);
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
            if (diff.requiresExplicitConfirmation() && !confirmHighRiskExpansion) {
                return rejected("HIGH_RISK_POLICY_EXPANSION_CONFIRMATION_REQUIRED",
                        "high-risk policy scope expansion needs explicit confirmation");
            }
            String digest = validationDigest(current);
            try {
                PolicyVersion published = repository.publishDraft(policySet, expectedLockVersion, digest,
                        publishedBy, clock.instant());
                return publishResult(ServiceResult.published(published), event(
                        ControlPlaneEvent.Type.POLICY_VERSION_PUBLISHED, published,
                        "policy.version.published", Map.of(
                                "validationDigest", digest,
                                "scopeExpansion", Boolean.toString(!diff.scopeExpansionRuleIds().isEmpty()))));
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    public ServiceResult<PolicyVersion> publish(PolicySetRef policySet, long expectedLockVersion) {
        return publish(policySet, expectedLockVersion, false);
    }

    public ServiceResult<PolicyVersion> publish(PolicySetRef policySet, long expectedLockVersion,
                                                 String publishedBy,
                                                 boolean confirmHighRiskExpansion) {
        return publish(policySet, expectedLockVersion, confirmHighRiskExpansion, publishedBy);
    }

    public ServiceResult<PolicyVersionDiff> diff(PolicySetRef fromVersion,
                                                  PolicySetRef toVersion) {
        Objects.requireNonNull(fromVersion, "policy diff source must not be null");
        Objects.requireNonNull(toVersion, "policy diff target must not be null");
        PolicyVersion from = repository.find(fromVersion).orElse(null);
        PolicyVersion to = repository.find(toVersion).orElse(null);
        if (from == null || to == null) return rejected("POLICY_VERSION_NOT_FOUND",
                "both policy versions are required for a diff");
        try {
            return ServiceResult.simulated(PolicyVersionDiff.compare(from, to));
        } catch (IllegalArgumentException failure) {
            return rejected("POLICY_SCOPE_MISMATCH", failure.getMessage());
        }
    }

    /** Reads a draft or published version and performs no writes or external calls. */
    public ServiceResult<PolicyEvaluation> simulate(PolicySetRef policySet,
                                                     com.ouisani.aios.core.controlplane.domain.resource.PolicyAction action) {
        Objects.requireNonNull(policySet, "policy simulation policy must not be null");
        Objects.requireNonNull(action, "policy simulation action must not be null");
        PolicyVersion version = repository.find(policySet).orElse(null);
        if (version == null) return rejected("POLICY_VERSION_NOT_FOUND",
                "policy version is not found");
        return ServiceResult.simulated(PolicyDecisionEngine.evaluate(version, action));
    }

    public ServiceResult<PolicyVersionBinding> bind(PolicyVersionBinding binding) {
        Objects.requireNonNull(binding, "policy version binding must not be null");
        synchronized (writeLock) {
            PolicyVersion version = repository.find(binding.policySet()).orElse(null);
            if (version == null) return rejected("POLICY_VERSION_NOT_FOUND",
                    "policy version is not found");
            if (!version.published()) return rejected("POLICY_VERSION_NOT_PUBLISHED",
                    "only a published policy version can be bound");
            if (!version.organizationId().equals(binding.organizationId())) {
                return rejected("POLICY_ORGANIZATION_MISMATCH",
                        "policy binding belongs to another organization");
            }
            if (!Objects.equals(version.sourceVersion(), binding.sourceVersion())) {
                return rejected("POLICY_SOURCE_VERSION_MISMATCH",
                        "policy binding source does not match the published version lineage");
            }
            if (!version.validationDigest().equals(binding.validationDigest())) {
                return rejected("POLICY_DIGEST_MISMATCH",
                        "policy binding digest does not match the published version");
            }
            Optional<PolicyVersionBinding> existing = repository.findBinding(binding.bindingId());
            if (existing.isPresent()) {
                return existing.get().equals(binding) ? ServiceResult.idempotent(existing.get())
                        : rejected("POLICY_BINDING_CONFLICT", "binding id selects another policy");
            }
            try {
                PolicyVersionBinding created = repository.insertBinding(binding);
                Map<String, String> bindingFields = new HashMap<>();
                bindingFields.put("bindingId", binding.bindingId().value());
                bindingFields.put("operator", binding.createdBy());
                bindingFields.put("validationDigest", binding.validationDigest());
                bindingFields.put("subjectScope", binding.subjectScope());
                bindingFields.put("resourceScope", binding.resourceScope());
                if (binding.sourceVersion() != null) {
                    bindingFields.put("sourcePolicyVersion",
                            Long.toString(binding.sourceVersion().version()));
                }
                return publishResult(ServiceResult.bound(created), event(
                        ControlPlaneEvent.Type.POLICY_VERSION_BOUND, version,
                        "policy.version.bound", bindingFields));
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    /**
     * Canonical-first migration boundary for a legacy P1 binding command.
     * The immutable policy version/binding and the old binding row are written
     * on the same connection.  A projection failure therefore rolls back the
     * canonical binding as well.
     */
    public CanonicalBindingResult bindLegacyPolicyWithProjection(
            PolicyBinding legacyBinding, String migrationOperator) {
        Objects.requireNonNull(legacyBinding, "legacy policy binding must not be null");
        String operator = migrationOperator == null || migrationOperator.isBlank()
                ? "legacy-p1-binding-migration" : migrationOperator.trim();
        if (operator.isBlank() || !operator.equals(operator.trim())) {
            return CanonicalBindingResult.rejected("POLICY_BINDING_OPERATOR_INVALID",
                    "policy binding operator is invalid");
        }
        synchronized (writeLock) {
            Instant boundAt = now();
            try {
                CanonicalBindingResult result = SqliteTransaction.execute(database,
                        connection -> bindLegacyPolicyWithProjection(connection, legacyBinding,
                                operator, boundAt));
                if (!result.accepted() || !result.created()) return result;
                try {
                    PolicyVersion version = repository.find(result.canonical().policySet()).orElse(null);
                    if (version == null) return result;
                    return result.withEventResult(publisher.publish(event(
                            ControlPlaneEvent.Type.POLICY_VERSION_BOUND, version,
                            "policy.version.bound", Map.of(
                                    "bindingId", result.canonical().bindingId().value(),
                                    "operator", operator,
                                    "projection", "p1"))));
                } catch (RuntimeException failure) {
                    return result.withEventResult(new DomainEventPublisher.PublishResult(
                            DomainEventPublisher.Outcome.REJECTED,
                            new StableId("event-policy-binding-publish-failed"),
                            "publisher_exception"));
                }
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return CanonicalBindingResult.rejected(failure.code(), failure.getMessage());
            } catch (ResourceSpaceRepository.ResourceRepositoryException failure) {
                return CanonicalBindingResult.rejected(failure.code(), failure.getMessage());
            } catch (RuntimeException failure) {
                return CanonicalBindingResult.rejected("POLICY_BINDING_ATOMICITY_FAILED",
                        "canonical policy binding and compatibility projection were rolled back");
            }
        }
    }

    private CanonicalBindingResult bindLegacyPolicyWithProjection(
            Connection connection, PolicyBinding legacyBinding, String operator, Instant boundAt)
            throws SQLException {
        ResourceSpaceRepository.VersionedPolicySet projection = ResourceSpaceRepository.findPolicy(
                connection, legacyBinding.policySet());
        if (projection == null) {
            return CanonicalBindingResult.rejected("POLICY_SET_NOT_FOUND",
                    "policy set is not found");
        }
        if (!projection.value().organizationId().equals(legacyBinding.organizationId())) {
            return CanonicalBindingResult.rejected("POLICY_ORGANIZATION_MISMATCH",
                    "policy belongs to another organization");
        }

        PolicyVersionRepository.LegacyImportResult imported = repository.importLegacyPolicy(
                connection, projection.value(), operator, boundAt);
        if (!imported.accepted()) {
            return CanonicalBindingResult.rejected(imported.code(), imported.message());
        }
        PolicyVersion canonicalVersion = imported.value();
        PolicyVersionBinding expected = new PolicyVersionBinding(
                legacyBinding.bindingId(), legacyBinding.organizationId(),
                canonicalVersion.policySet(),
                legacyBinding.agentProfileId() == null ? "organization"
                        : "profile:" + legacyBinding.agentProfileId().value(),
                legacyBinding.missionId() == null ? "legacy-policy-binding"
                        : "mission:" + legacyBinding.missionId().value(),
                boundAt, operator, canonicalVersion.sourceVersion(),
                canonicalVersion.validationDigest());

        PolicyVersionBinding existingCanonical = repository.findBindingOnConnection(connection,
                expected.bindingId());
        if (existingCanonical != null && !sameBindingScope(existingCanonical, expected)) {
            return CanonicalBindingResult.rejected("POLICY_BINDING_CONFLICT",
                    "binding id selects another canonical policy scope");
        }
        PolicyBinding existingProjection = ResourceSpaceRepository.findBinding(connection,
                legacyBinding.bindingId());
        if (existingProjection != null && !existingProjection.equals(legacyBinding)) {
            return CanonicalBindingResult.rejected("POLICY_BINDING_PROJECTION_CONFLICT",
                    "binding id selects another legacy policy scope");
        }
        PolicyVersionBinding canonical = existingCanonical == null
                ? repository.insertBinding(connection, expected) : existingCanonical;
        PolicyBinding projectionValue = existingProjection == null
                ? projectionBinding(connection, legacyBinding, boundAt) : existingProjection;
        boolean created = existingCanonical == null || existingProjection == null
                || imported.created();
        return CanonicalBindingResult.accepted(created ? Outcome.BOUND : Outcome.IDEMPOTENT,
                canonical, projectionValue, created);
    }

    private static boolean sameBindingScope(PolicyVersionBinding left,
                                             PolicyVersionBinding right) {
        return left.bindingId().equals(right.bindingId())
                && left.organizationId().equals(right.organizationId())
                && left.policySet().equals(right.policySet())
                && left.subjectScope().equals(right.subjectScope())
                && left.resourceScope().equals(right.resourceScope())
                && Objects.equals(left.sourceVersion(), right.sourceVersion())
                && left.validationDigest().equals(right.validationDigest());
    }

    private PolicyBinding projectionBinding(Connection connection, PolicyBinding value,
                                            Instant boundAt) throws SQLException {
        return bindingProjectionWriter.insert(connection, value, boundAt.toEpochMilli());
    }

    public ServiceResult<RunPolicyVersionBinding> bindRun(StableId runId,
                                                             StableId bindingId,
                                                             String boundBy) {
        Objects.requireNonNull(runId, "run id must not be null");
        Objects.requireNonNull(bindingId, "policy binding id must not be null");
        if (boundBy == null || boundBy.isBlank() || !boundBy.equals(boundBy.trim())) {
            return rejected("POLICY_BIND_OPERATOR_REQUIRED",
                    "run policy binding operator is required");
        }
        synchronized (writeLock) {
            PolicyVersionBinding binding = repository.findBinding(bindingId).orElse(null);
            if (binding == null) return rejected("POLICY_BINDING_NOT_FOUND",
                    "policy binding is not found");
            PolicyVersion version = repository.find(binding.policySet()).orElse(null);
            if (version == null || !version.published()) return rejected("POLICY_VERSION_NOT_PUBLISHED",
                    "run can only bind a published policy version");
            RunPolicyVersionBinding value = new RunPolicyVersionBinding(runId,
                    binding.organizationId(), binding.policySet(), binding.bindingId(),
                    clock.instant(), boundBy, version.validationDigest());
            Optional<RunPolicyVersionBinding> existing = repository.findRunBinding(runId);
            if (existing.isPresent()) {
                return existing.get().equals(value) ? ServiceResult.idempotent(existing.get())
                        : rejected("RUN_POLICY_BINDING_CONFLICT", "run already has another policy version");
            }
            try {
                return ServiceResult.bound(repository.bindRun(value));
            } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
                return rejected(failure.code(), failure.getMessage());
            }
        }
    }

    public Optional<PolicyVersion> find(PolicySetRef ref) {
        return repository.find(ref);
    }

    public Optional<PolicyVersion> findPublished(StableId organizationId, StableId policySetId) {
        return repository.findPublished(organizationId, policySetId);
    }

    /**
     * Finds the durable binding for a concrete published policy version.
     * Returning the binding (rather than only the PolicyVersion) lets a Run
     * carry the exact scope and validation digest it used.
     */
    public Optional<PolicyVersionBinding> findBinding(StableId organizationId,
                                                       PolicySetRef policySet) {
        return repository.findBinding(organizationId, policySet);
    }

    public List<PolicyVersionBinding> findBindings(StableId organizationId,
                                                   PolicySetRef policySet) {
        return repository.findBindings(organizationId, policySet);
    }

    public Optional<PolicyVersionBinding> findBinding(StableId bindingId) {
        return repository.findBinding(bindingId);
    }

    public Optional<RunPolicyVersionBinding> findRunBinding(StableId runId) {
        return repository.findRunBinding(runId);
    }

    private PolicyVersionDiff diffForPublication(PolicyVersion current) {
        if (current.sourceVersion() == null) return PolicyVersionDiff.fromDenyAll(current);
        PolicyVersion source = repository.find(current.sourceVersion()).orElse(null);
        if (source == null) throw new PolicyVersionRepository.PolicyVersionRepositoryException(
                "SOURCE_POLICY_VERSION_NOT_FOUND", "source policy version is not found");
        return PolicyVersionDiff.compare(source, current);
    }

    private ServiceResult<PolicyVersion> insertDraft(PolicyVersion value,
                                                      ControlPlaneEvent.Type eventType,
                                                      String kind) {
        try {
            PolicyVersion created = repository.insertDraft(value);
            return publishResult(ServiceResult.created(created), event(eventType, created, kind,
                    Map.of("operator", value.createdBy())));
        } catch (PolicyVersionRepository.PolicyVersionRepositoryException failure) {
            return rejected(failure.code(), failure.getMessage());
        }
    }

    private EventEnvelope event(ControlPlaneEvent.Type type, PolicyVersion value,
                                String kind, Map<String, String> extra) {
        Map<String, String> fields = new HashMap<>();
        fields.put("policyVersion", Long.toString(value.policySet().version()));
        fields.put("status", value.status().name());
        fields.put("effectiveScope", value.effectiveScope());
        fields.put("createdBy", value.createdBy());
        if (!value.validationDigest().isEmpty()) {
            fields.put("validationDigest", value.validationDigest());
        }
        if (value.sourceVersion() != null) {
            fields.put("sourcePolicyVersion", Long.toString(value.sourceVersion().version()));
        }
        if (value.publishedBy() != null) fields.put("publishedBy", value.publishedBy());
        if (value.publishedAt() != null) fields.put("publishedAt", value.publishedAt().toString());
        fields.putAll(extra);
        return new EventEnvelope(SchemaVersion.V1_0, new StableId("event-" + UUID.randomUUID()),
                type, 0, clock.instant(), "policy-version-service", new EventPayload.Data(kind, fields),
                value.organizationId(), null, null, null, null, null, null, null,
                value.policySet().policySetId());
    }

    private <T> ServiceResult<T> publishResult(ServiceResult<T> result, EventEnvelope event) {
        try {
            return result.withEventResult(publisher.publish(event));
        } catch (RuntimeException failure) {
            return result.withEventResult(new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.REJECTED, event.eventId(), "publisher_exception"));
        }
    }

    static String validationDigestForImport(PolicyVersion value) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(value.organizationId().value()).append('|')
                .append(value.policySet().policySetId().value()).append('|')
                .append(value.policySet().version()).append('|')
                .append(value.effectiveScope()).append('|');
        value.rules().stream().sorted(Comparator.comparing(rule -> rule.ruleId().value()))
                .forEach(rule -> canonical.append(rule.ruleId().value()).append('|')
                        .append(rule.subject()).append('|').append(rule.capabilityId().value()).append('|')
                        .append(rule.resourceSelector()).append('|').append(rule.condition()).append('|')
                        .append(rule.effect()).append('|').append(rule.risk()).append('|')
                        .append(rule.approvalRoute()).append('|').append(rule.ttl().toNanos()).append('|')
                        .append(rule.priority()).append(';'));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte valueByte : digest) hex.append(String.format("%02x", valueByte));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required for policy digests", impossible);
        }
    }

    private static String validationDigest(PolicyVersion value) {
        return validationDigestForImport(value);
    }

    private Instant now() {
        Instant value = clock.instant();
        if (value.isBefore(Instant.EPOCH)) {
            throw new IllegalStateException("clock returned a negative timestamp");
        }
        return value;
    }

    private static <T> ServiceResult<T> rejected(String code, String message) {
        Outcome outcome = code.contains("NOT_FOUND") ? Outcome.NOT_FOUND
                : code.contains("CONFLICT") || code.contains("EXPECTED_VERSION") ? Outcome.CONFLICT
                : Outcome.REJECTED;
        return new ServiceResult<>(outcome, null, new ServiceError(code, message), null);
    }

    public enum Outcome {
        CREATED,
        UPDATED,
        PUBLISHED,
        BOUND,
        SIMULATED,
        IDEMPOTENT,
        NOT_FOUND,
        CONFLICT,
        REJECTED
    }

    /** Result of the atomic canonical PolicyVersion + P1 projection command. */
    public record CanonicalProjectionResult(
            Outcome outcome,
            PolicyVersion canonical,
            ResourceSpaceRepository.VersionedPolicySet projection,
            ServiceError error,
            boolean created,
            DomainEventPublisher.PublishResult eventResult
    ) {
        public CanonicalProjectionResult {
            outcome = Objects.requireNonNull(outcome, "policy projection outcome must not be null");
            if ((outcome == Outcome.PUBLISHED || outcome == Outcome.IDEMPOTENT)
                    && (canonical == null || projection == null)) {
                throw new IllegalArgumentException("accepted projection result needs both facts");
            }
            if (outcome == Outcome.REJECTED && error == null) {
                throw new IllegalArgumentException("rejected projection result needs an error");
            }
        }

        public boolean accepted() {
            return outcome == Outcome.PUBLISHED || outcome == Outcome.IDEMPOTENT;
        }

        private CanonicalProjectionResult withEventResult(
                DomainEventPublisher.PublishResult result) {
            return new CanonicalProjectionResult(outcome, canonical, projection, error,
                    created, result);
        }

        private static CanonicalProjectionResult accepted(Outcome outcome,
                                                           PolicyVersion canonical,
                                                           ResourceSpaceRepository.VersionedPolicySet projection,
                                                           boolean created) {
            return new CanonicalProjectionResult(outcome, canonical, projection, null,
                    created, null);
        }

        private static CanonicalProjectionResult rejected(String code, String message) {
            return new CanonicalProjectionResult(Outcome.REJECTED, null, null,
                    new ServiceError(code, message), false, null);
        }
    }

    /** Result of the atomic canonical PolicyVersionBinding plus P1 projection command. */
    public record CanonicalBindingResult(
            Outcome outcome,
            PolicyVersionBinding canonical,
            PolicyBinding projection,
            ServiceError error,
            boolean created,
            DomainEventPublisher.PublishResult eventResult
    ) {
        public CanonicalBindingResult {
            outcome = Objects.requireNonNull(outcome, "policy binding outcome must not be null");
            if ((outcome == Outcome.BOUND || outcome == Outcome.IDEMPOTENT)
                    && (canonical == null || projection == null)) {
                throw new IllegalArgumentException("accepted binding result needs both facts");
            }
            if (outcome == Outcome.REJECTED && error == null) {
                throw new IllegalArgumentException("rejected binding result needs an error");
            }
        }

        public boolean accepted() {
            return outcome == Outcome.BOUND || outcome == Outcome.IDEMPOTENT;
        }

        private CanonicalBindingResult withEventResult(
                DomainEventPublisher.PublishResult result) {
            return new CanonicalBindingResult(outcome, canonical, projection, error,
                    created, result);
        }

        private static CanonicalBindingResult accepted(Outcome outcome,
                                                        PolicyVersionBinding canonical,
                                                        PolicyBinding projection,
                                                        boolean created) {
            return new CanonicalBindingResult(outcome, canonical, projection, null,
                    created, null);
        }

        private static CanonicalBindingResult rejected(String code, String message) {
            return new CanonicalBindingResult(Outcome.REJECTED, null, null,
                    new ServiceError(code, message), false, null);
        }
    }

    @FunctionalInterface
    interface PolicyProjectionWriter {
        ResourceSpaceRepository.VersionedPolicySet insert(Connection connection,
                                                           PolicySet value,
                                                           long now) throws SQLException;
    }

    @FunctionalInterface
    interface PolicyBindingProjectionWriter {
        PolicyBinding insert(Connection connection, PolicyBinding value,
                             long now) throws SQLException;
    }

    public record ServiceError(String code, String message) {
        public ServiceError {
            code = Objects.requireNonNull(code, "policy service error code must not be null");
            message = Objects.requireNonNull(message, "policy service error message must not be null");
        }
    }

    public record ServiceResult<T>(Outcome outcome, T value, ServiceError error,
                                   DomainEventPublisher.PublishResult eventResult) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome, "policy service outcome must not be null");
            if ((outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.PUBLISHED || outcome == Outcome.BOUND
                    || outcome == Outcome.SIMULATED || outcome == Outcome.IDEMPOTENT)
                    && value == null) {
                throw new IllegalArgumentException("accepted policy result needs a value");
            }
        }

        public boolean accepted() {
            return outcome == Outcome.CREATED || outcome == Outcome.UPDATED
                    || outcome == Outcome.PUBLISHED || outcome == Outcome.BOUND
                    || outcome == Outcome.SIMULATED || outcome == Outcome.IDEMPOTENT;
        }

        private ServiceResult<T> withEventResult(DomainEventPublisher.PublishResult event) {
            return new ServiceResult<>(outcome, value, error, event);
        }

        private static <T> ServiceResult<T> created(T value) {
            return new ServiceResult<>(Outcome.CREATED, value, null, null);
        }

        private static <T> ServiceResult<T> updated(T value) {
            return new ServiceResult<>(Outcome.UPDATED, value, null, null);
        }

        private static <T> ServiceResult<T> published(T value) {
            return new ServiceResult<>(Outcome.PUBLISHED, value, null, null);
        }

        private static <T> ServiceResult<T> bound(T value) {
            return new ServiceResult<>(Outcome.BOUND, value, null, null);
        }

        private static <T> ServiceResult<T> simulated(T value) {
            return new ServiceResult<>(Outcome.SIMULATED, value, null, null);
        }

        private static <T> ServiceResult<T> idempotent(T value) {
            return new ServiceResult<>(Outcome.IDEMPOTENT, value, null, null);
        }
    }
}
