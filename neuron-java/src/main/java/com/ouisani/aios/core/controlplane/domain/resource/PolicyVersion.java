package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable, versioned policy rule set. */
public record PolicyVersion(
        PolicySetRef policySet,
        StableId organizationId,
        PolicyVersionStatus status,
        Instant createdAt,
        String createdBy,
        PolicySetRef sourceVersion,
        List<PolicyRule> rules,
        String validationDigest,
        String effectiveScope,
        long lockVersion,
        String publishedBy,
        Instant publishedAt
) {

    /** Compatibility constructor for drafts created before publication audit fields existed. */
    public PolicyVersion(PolicySetRef policySet, StableId organizationId,
                         PolicyVersionStatus status, Instant createdAt, String createdBy,
                         PolicySetRef sourceVersion, List<PolicyRule> rules,
                         String validationDigest, String effectiveScope, long lockVersion) {
        this(policySet, organizationId, status, createdAt, createdBy, sourceVersion, rules,
                validationDigest, effectiveScope, lockVersion, null, null);
    }

    public PolicyVersion {
        policySet = Objects.requireNonNull(policySet, "policy version ref must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "policy version organization must not be null");
        status = Objects.requireNonNull(status, "policy version status must not be null");
        createdAt = Objects.requireNonNull(createdAt, "policy version createdAt must not be null");
        createdBy = requiredText(createdBy, "policy version createdBy", 256);
        if (sourceVersion != null) {
            if (sourceVersion.equals(policySet)) {
                throw new IllegalArgumentException("policy version cannot source itself");
            }
            if (!sourceVersion.policySetId().equals(policySet.policySetId())) {
                throw new IllegalArgumentException("policy version source must use the same policy set");
            }
        }
        rules = immutableRules(rules);
        validationDigest = validationDigest == null ? "" : validationDigest.trim();
        if (!validationDigest.isEmpty()
                && !validationDigest.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("policy validation digest must be SHA-256 hex");
        }
        effectiveScope = requiredText(effectiveScope, "policy effective scope", 512);
        if (lockVersion < 0) throw new IllegalArgumentException("policy lock version must not be negative");
        if (status == PolicyVersionStatus.PUBLISHED && validationDigest.isEmpty()) {
            throw new IllegalArgumentException("published policy needs a validation digest");
        }
        if (status == PolicyVersionStatus.PUBLISHED) {
            publishedBy = requiredText(publishedBy, "policy publishedBy", 256);
            publishedAt = Objects.requireNonNull(publishedAt,
                    "published policy publishedAt must not be null");
        } else if (status == PolicyVersionStatus.DRAFT
                && (publishedBy != null || publishedAt != null)) {
            throw new IllegalArgumentException("draft policy must not have publication audit fields");
        } else if ((publishedBy == null) != (publishedAt == null)) {
            throw new IllegalArgumentException("policy publication audit fields must be complete");
        }
    }

    public boolean published() {
        return status == PolicyVersionStatus.PUBLISHED;
    }

    /**
     * A Run that already captured this immutable version may continue to use
     * it after a newer version retires it. New bindings still require
     * PUBLISHED, but retirement must not rewrite historical Run semantics.
     */
    public boolean usableForExistingRun() {
        return status == PolicyVersionStatus.PUBLISHED || status == PolicyVersionStatus.RETIRED;
    }

    public PolicyVersion withRules(List<PolicyRule> nextRules) {
        if (!status.editable()) throw new IllegalStateException("published policy versions are immutable");
        return new PolicyVersion(policySet, organizationId, status, createdAt, createdBy,
                sourceVersion, nextRules, "", effectiveScope, lockVersion, null, null);
    }

    public PolicyVersion withPublishedDigest(String digest) {
        return new PolicyVersion(policySet, organizationId, PolicyVersionStatus.PUBLISHED,
                createdAt, createdBy, sourceVersion, rules, digest, effectiveScope, lockVersion,
                createdBy, createdAt);
    }

    public PolicyVersion withPublishedAudit(String digest, String operator, Instant publishedAt) {
        return new PolicyVersion(policySet, organizationId, PolicyVersionStatus.PUBLISHED,
                createdAt, createdBy, sourceVersion, rules, digest, effectiveScope, lockVersion,
                operator, publishedAt);
    }

    private static List<PolicyRule> immutableRules(List<PolicyRule> values) {
        List<PolicyRule> copy = values == null ? List.of() : List.copyOf(values);
        Set<StableId> ids = new HashSet<>();
        for (PolicyRule rule : copy) {
            Objects.requireNonNull(rule, "policy rule must not be null");
            if (!ids.add(rule.ruleId())) throw new IllegalArgumentException("duplicate policy rule id");
        }
        return copy;
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
