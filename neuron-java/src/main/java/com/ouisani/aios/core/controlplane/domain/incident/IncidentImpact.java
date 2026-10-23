package com.ouisani.aios.core.controlplane.domain.incident;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;

/** Explicit impact scope; null means that dimension is not applicable. */
public record IncidentImpact(
        StableId organizationId,
        StableId runId,
        StableId executorId,
        StableId nodeId,
        StableId agentInstanceId,
        StableId leaseId,
        String currentAction,
        String providerKey
) {
    /** Compatibility constructor used by system-level and legacy callers. */
    public IncidentImpact(StableId organizationId, StableId runId, StableId executorId,
                          StableId nodeId, String currentAction) {
        this(organizationId, runId, executorId, nodeId, null, null, currentAction, null);
    }

    /** Compatibility constructor for the v38 persisted Incident shape. */
    public IncidentImpact(StableId organizationId, StableId runId, StableId executorId,
                          StableId nodeId, StableId agentInstanceId, StableId leaseId,
                          String currentAction) {
        this(organizationId, runId, executorId, nodeId, agentInstanceId, leaseId,
                currentAction, null);
    }

    public IncidentImpact {
        if (organizationId == null && runId == null && executorId == null && nodeId == null
                && providerKey == null) {
            throw new IllegalArgumentException("incident impact needs at least one stable id or provider key");
        }
        if (runId == null && (nodeId != null || agentInstanceId != null || leaseId != null)) {
            throw new IllegalArgumentException("node, agent instance and lease impacts need a run");
        }
        if (leaseId != null && agentInstanceId == null) {
            throw new IllegalArgumentException("lease impact needs an agent instance");
        }
        if (agentInstanceId != null && runId == null) {
            throw new IllegalArgumentException("agent instance impact needs a run");
        }
        currentAction = normalize(currentAction, "currentAction", 256);
        providerKey = normalize(providerKey, "providerKey", 512);
    }

    private static String normalize(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (!result.equals(value) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return EvidenceSanitizer.redact(result);
    }
}
