package com.ouisani.aios.core.controlplane.domain.organization;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Immutable digital organization boundary. */
public record Organization(
        StableId organizationId,
        String name,
        OrganizationStatus status,
        StableId policySetId
) {

    public Organization {
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        name = requireName(name);
        status = Objects.requireNonNull(status, "organization status must not be null");
    }

    public Organization(StableId organizationId, String name, OrganizationStatus status) {
        this(organizationId, name, status, null);
    }

    public Organization withStatus(OrganizationStatus nextStatus) {
        Objects.requireNonNull(nextStatus, "next status must not be null");
        if (nextStatus == status) return this;
        if (!status.canTransitionTo(nextStatus)) {
            throw new IllegalStateException("illegal organization status transition");
        }
        return new Organization(organizationId, name, nextStatus, policySetId);
    }

    private static String requireName(String value) {
        String result = Objects.requireNonNull(value, "organization name must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException("organization name must not be blank or padded");
        }
        return result;
    }
}
