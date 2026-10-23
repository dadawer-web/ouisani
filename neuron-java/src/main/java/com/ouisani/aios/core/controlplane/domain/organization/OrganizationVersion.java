package com.ouisani.aios.core.controlplane.domain.organization;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of an Organization's role/profile/assignment graph.
 * Published snapshots are never edited in place; a later draft references the
 * published snapshot it was based on.
 */
public record OrganizationVersion(
        StableId organizationVersionId,
        StableId organizationId,
        long revision,
        OrganizationVersionStatus status,
        Instant createdAt,
        String createdBy,
        StableId sourceVersionId,
        List<RoleDefinition> roles,
        List<AgentProfile> profiles,
        List<ExecutorAssignment> assignments,
        long version
) {

    public OrganizationVersion {
        organizationVersionId = Objects.requireNonNull(organizationVersionId,
                "organization version id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        if (revision < 1) throw new IllegalArgumentException("organization revision must be positive");
        status = Objects.requireNonNull(status, "organization version status must not be null");
        createdAt = Objects.requireNonNull(createdAt, "organization version createdAt must not be null");
        createdBy = requiredText(createdBy, "organization version createdBy");
        if (sourceVersionId != null && sourceVersionId.equals(organizationVersionId)) {
            throw new IllegalArgumentException("organization version cannot source itself");
        }
        roles = immutableRoles(roles, organizationId);
        profiles = immutableProfiles(profiles, organizationId);
        assignments = immutableAssignments(assignments, organizationId);
        if (version < 0) throw new IllegalArgumentException("organization version lock must not be negative");
    }

    public boolean published() {
        return status == OrganizationVersionStatus.PUBLISHED;
    }

    public OrganizationVersion withStatus(OrganizationVersionStatus nextStatus) {
        return new OrganizationVersion(organizationVersionId, organizationId, revision,
                nextStatus, createdAt, createdBy, sourceVersionId, roles, profiles,
                assignments, version);
    }

    public OrganizationVersion withSnapshot(List<RoleDefinition> nextRoles,
                                             List<AgentProfile> nextProfiles,
                                             List<ExecutorAssignment> nextAssignments) {
        if (!status.editable()) {
            throw new IllegalStateException("only a draft organization version can be edited");
        }
        return new OrganizationVersion(organizationVersionId, organizationId, revision,
                status, createdAt, createdBy, sourceVersionId, nextRoles, nextProfiles,
                nextAssignments, version);
    }

    private static List<RoleDefinition> immutableRoles(List<RoleDefinition> values,
                                                       StableId organizationId) {
        List<RoleDefinition> copy = values == null ? List.of() : List.copyOf(values);
        Set<StableId> ids = new HashSet<>();
        for (RoleDefinition role : copy) {
            Objects.requireNonNull(role, "organization version role must not be null");
            if (!organizationId.equals(role.organizationId())) {
                throw new IllegalArgumentException("role belongs to another organization");
            }
            if (!ids.add(role.roleId())) throw new IllegalArgumentException("duplicate role id");
        }
        return copy;
    }

    private static List<AgentProfile> immutableProfiles(List<AgentProfile> values,
                                                        StableId organizationId) {
        List<AgentProfile> copy = values == null ? List.of() : List.copyOf(values);
        Set<StableId> ids = new HashSet<>();
        for (AgentProfile profile : copy) {
            Objects.requireNonNull(profile, "organization version profile must not be null");
            if (!organizationId.equals(profile.organizationId())) {
                throw new IllegalArgumentException("profile belongs to another organization");
            }
            if (!ids.add(profile.agentProfileId())) {
                throw new IllegalArgumentException("duplicate agent profile id");
            }
        }
        return copy;
    }

    private static List<ExecutorAssignment> immutableAssignments(
            List<ExecutorAssignment> values, StableId organizationId) {
        List<ExecutorAssignment> copy = values == null ? List.of() : List.copyOf(values);
        Set<StableId> ids = new HashSet<>();
        for (ExecutorAssignment assignment : copy) {
            Objects.requireNonNull(assignment, "organization version assignment must not be null");
            if (!organizationId.equals(assignment.organizationId())) {
                throw new IllegalArgumentException("assignment belongs to another organization");
            }
            if (!ids.add(assignment.assignmentId())) {
                throw new IllegalArgumentException("duplicate assignment id");
            }
        }
        return copy;
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 256) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
