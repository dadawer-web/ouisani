package com.ouisani.aios.sdk.v1;

import java.util.LinkedHashMap;
import java.util.Map;

/** Run-scoped identity; it is distinct from the long-lived AgentProfile. */
public record AgentInstance(
        StableId agentInstanceId,
        StableId organizationId,
        StableId runId,
        StableId agentProfileId,
        StableId executorId
) {
    public AgentInstance {
        agentInstanceId = java.util.Objects.requireNonNull(agentInstanceId, "agent instance id must not be null");
        organizationId = java.util.Objects.requireNonNull(organizationId, "organization id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "run id must not be null");
        agentProfileId = java.util.Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "executor id must not be null");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("agentInstanceId", agentInstanceId.value());
        result.put("organizationId", organizationId.value());
        result.put("runId", runId.value());
        result.put("agentProfileId", agentProfileId.value());
        result.put("executorId", executorId.value());
        return Map.copyOf(result);
    }
}
