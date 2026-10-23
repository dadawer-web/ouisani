package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** A versioned logical assignment; it does not contain an executor implementation. */
public record Assignment(
        StableId assignmentId,
        StableId organizationId,
        StableId agentProfileId,
        StableId roleId,
        StableId executorId,
        int priority,
        Instant validFrom,
        Instant validUntil
) {
    public Assignment {
        assignmentId = java.util.Objects.requireNonNull(assignmentId, "assignment id must not be null");
        organizationId = java.util.Objects.requireNonNull(organizationId, "organization id must not be null");
        agentProfileId = java.util.Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
        roleId = java.util.Objects.requireNonNull(roleId, "role id must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "executor id must not be null");
        if (priority < 0) throw new IllegalArgumentException("assignment priority must not be negative");
        validFrom = java.util.Objects.requireNonNull(validFrom, "assignment start must not be null");
        if (validUntil != null && !validUntil.isAfter(validFrom)) {
            throw new IllegalArgumentException("assignment end must be after start");
        }
    }

    public boolean isValidAt(Instant instant) {
        java.util.Objects.requireNonNull(instant, "instant must not be null");
        return !instant.isBefore(validFrom) && (validUntil == null || instant.isBefore(validUntil));
    }

    /** Wire shape stays compatible with the v1 assignment object. */
    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("assignmentId", assignmentId.value());
        result.put("agentProfileId", agentProfileId.value());
        result.put("roleId", roleId.value());
        result.put("executorId", executorId.value());
        result.put("priority", priority);
        return Map.copyOf(result);
    }
}
