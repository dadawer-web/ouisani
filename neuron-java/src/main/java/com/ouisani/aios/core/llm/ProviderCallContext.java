package com.ouisani.aios.core.llm;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/**
 * Explicit, non-secret correlation context for a provider call.  It is used
 * to mark the affected durable node and incident; it is not a business-state
 * source and contains no prompt, credential or provider response.
 */
public record ProviderCallContext(
        StableId organizationId,
        StableId runId,
        StableId nodeId,
        StableId agentInstanceId,
        StableId agentProfileId,
        StableId executorId,
        StableId missionId,
        StableId resourceSpaceId,
        StableId actionId,
        String operation
) {
    public ProviderCallContext {
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        operation = safeOperation(operation);
        if (nodeId == null && actionId != null) {
            throw new IllegalArgumentException("action context requires a node");
        }
    }

    public static ProviderCallContext from(
            com.ouisani.aios.core.controlplane.adapter.AgentAdapter.StartRequest request,
            StableId nodeId) {
        Objects.requireNonNull(request, "adapter start request must not be null");
        return new ProviderCallContext(request.assignment().organizationId(), request.runId(), nodeId,
                request.agentInstance().agentInstanceId(), request.agentInstance().agentProfileId(),
                request.agentInstance().executorId(), null,
                request.resourceScope().resourceSpace().resourceSpaceId(), null, "llm.inference");
    }

    private static String safeOperation(String value) {
        String result = Objects.requireNonNull(value, "provider operation must not be null").trim();
        if (result.isBlank() || !result.equals(value) || result.length() > 128
                || !result.matches("[A-Za-z0-9._:/-]+")) {
            throw new IllegalArgumentException("provider operation is invalid");
        }
        return result;
    }
}
