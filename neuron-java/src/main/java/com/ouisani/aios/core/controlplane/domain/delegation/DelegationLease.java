package com.ouisani.aios.core.controlplane.domain.delegation;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Immutable persisted delegation from one AgentInstance to another. */
public record DelegationLease(StableId delegationId,
                              StableId organizationId,
                              StableId runId,
                              StableId parentDelegationId,
                              StableId delegatorAgentInstanceId,
                              StableId delegateeAgentInstanceId,
                              Set<String> capabilitySet,
                              DelegationResourceScope resourceScope,
                              DelegationBudget budget,
                              Instant issuedAt,
                              Instant expiresAt,
                              DelegationLeaseStatus status,
                              String reason,
                              long version) {

    public DelegationLease {
        delegationId = Objects.requireNonNull(delegationId, "delegation id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        delegatorAgentInstanceId = Objects.requireNonNull(
                delegatorAgentInstanceId, "delegator agent instance id must not be null");
        delegateeAgentInstanceId = Objects.requireNonNull(
                delegateeAgentInstanceId, "delegatee agent instance id must not be null");
        if (delegatorAgentInstanceId.equals(delegateeAgentInstanceId)) {
            throw new IllegalArgumentException("delegator and delegatee must be different instances");
        }
        if (capabilitySet == null || capabilitySet.isEmpty()) {
            throw new IllegalArgumentException("delegation capability set must not be empty");
        }
        LinkedHashSet<String> capabilities = new LinkedHashSet<>();
        for (String capability : capabilitySet) {
            if (capability == null || capability.isBlank()) {
                throw new IllegalArgumentException("delegation capability must not be blank");
            }
            capabilities.add(capability.trim());
        }
        capabilitySet = Set.copyOf(capabilities);
        resourceScope = Objects.requireNonNull(resourceScope, "delegation resource scope must not be null");
        budget = Objects.requireNonNull(budget, "delegation budget must not be null");
        issuedAt = Objects.requireNonNull(issuedAt, "delegation issuedAt must not be null");
        expiresAt = Objects.requireNonNull(expiresAt, "delegation expiresAt must not be null");
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("delegation expiry must be after issue time");
        }
        status = Objects.requireNonNull(status, "delegation status must not be null");
        reason = Objects.requireNonNull(reason, "delegation reason must not be null");
        if (reason.isBlank()) throw new IllegalArgumentException("delegation reason must not be blank");
        if (version < 0) throw new IllegalArgumentException("delegation version must not be negative");
    }

    public boolean isValidAt(Instant now) {
        Objects.requireNonNull(now, "delegation validation time must not be null");
        return status == DelegationLeaseStatus.ACTIVE
                && !now.isBefore(issuedAt)
                && now.isBefore(expiresAt);
    }

    public DelegationLease withStatus(DelegationLeaseStatus nextStatus, String nextReason) {
        return new DelegationLease(delegationId, organizationId, runId, parentDelegationId,
                delegatorAgentInstanceId, delegateeAgentInstanceId, capabilitySet, resourceScope,
                budget, issuedAt, expiresAt, nextStatus, nextReason, version + 1);
    }
}
