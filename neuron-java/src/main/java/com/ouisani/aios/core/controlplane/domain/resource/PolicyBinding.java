package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Binds a policy version to an organization, profile, or mission scope. */
public record PolicyBinding(
        StableId bindingId,
        StableId organizationId,
        PolicySetRef policySet,
        StableId agentProfileId,
        StableId missionId
) {
    public PolicyBinding {
        bindingId = Objects.requireNonNull(bindingId, "binding id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        policySet = Objects.requireNonNull(policySet, "policy set must not be null");
        if (agentProfileId == null && missionId == null) {
            // Organization-level binding is explicit through both optional
            // fields being null; the organization itself is the scope.
        }
    }
}
