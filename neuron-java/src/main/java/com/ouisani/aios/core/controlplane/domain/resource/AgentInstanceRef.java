package com.ouisani.aios.core.controlplane.domain.resource;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Run-scoped Agent identity; it cannot mutate the long-lived AgentProfile. */
public record AgentInstanceRef(
        StableId agentInstanceId,
        StableId runId,
        StableId agentProfileId,
        StableId roleId,
        StableId executorId,
        StableId parentAgentInstanceId
) {

    public AgentInstanceRef {
        agentInstanceId = Objects.requireNonNull(agentInstanceId, "agent instance id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        agentProfileId = Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
        roleId = Objects.requireNonNull(roleId, "role id must not be null");
        executorId = Objects.requireNonNull(executorId, "executor id must not be null");
    }

    public AgentInstanceRef(StableId agentInstanceId,
                            StableId runId,
                            StableId agentProfileId,
                            StableId roleId,
                            StableId executorId) {
        this(agentInstanceId, runId, agentProfileId, roleId, executorId, null);
    }
}
