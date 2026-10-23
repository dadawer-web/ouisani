package com.ouisani.aios.core.controlplane.domain.runtime;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Immutable read model of a persisted Run-scoped AgentInstance fact. */
public record AgentInstanceStateFact(
        StableId agentInstanceId,
        StableId organizationId,
        StableId runId,
        StableId nodeId,
        StableId agentProfileId,
        StableId roleId,
        StableId executorId,
        StableId parentAgentInstanceId,
        AgentInstanceLifecycleState state,
        long version,
        long lastEventSequence,
        String reasonCode,
        String identityGapCode,
        Instant createdAt,
        Instant updatedAt
) {
    public AgentInstanceStateFact {
        agentInstanceId = Objects.requireNonNull(agentInstanceId);
        organizationId = Objects.requireNonNull(organizationId);
        runId = Objects.requireNonNull(runId);
        nodeId = Objects.requireNonNull(nodeId);
        state = Objects.requireNonNull(state);
        if (version < 0 || lastEventSequence < 0) {
            throw new IllegalArgumentException("agent instance counters must not be negative");
        }
        createdAt = Objects.requireNonNull(createdAt);
        updatedAt = Objects.requireNonNull(updatedAt);
        reasonCode = normalize(reasonCode);
        identityGapCode = normalize(identityGapCode);
        if (identityGapCode == null
                && (agentProfileId == null || roleId == null || executorId == null)) {
            throw new IllegalArgumentException(
                    "complete AgentInstance identity requires profile, role and executor");
        }
    }

    public boolean identityComplete() {
        return agentProfileId != null && roleId != null && executorId != null
                && identityGapCode == null;
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        if (!value.equals(value.trim())) throw new IllegalArgumentException("fact text is padded");
        return value;
    }
}
