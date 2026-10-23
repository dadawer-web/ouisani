package com.ouisani.aios.core.controlplane.domain.organization;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Immutable, replaceable binding from a logical AgentProfile to an Executor. */
public record ExecutorAssignment(
        StableId assignmentId,
        StableId organizationId,
        StableId agentProfileId,
        StableId executorId,
        int priority,
        Instant validFrom,
        Instant validUntil
) {

    public ExecutorAssignment {
        assignmentId = Objects.requireNonNull(assignmentId, "assignment id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "organization id must not be null");
        agentProfileId = Objects.requireNonNull(agentProfileId, "agent profile id must not be null");
        executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        if (priority < 0) throw new IllegalArgumentException("assignment priority must not be negative");
        validFrom = Objects.requireNonNull(validFrom, "assignment validFrom must not be null");
        if (validUntil != null && !validUntil.isAfter(validFrom)) {
            throw new IllegalArgumentException("assignment validUntil must be after validFrom");
        }
    }

    public boolean isValidAt(Instant instant) {
        Objects.requireNonNull(instant, "instant must not be null");
        return !instant.isBefore(validFrom)
                && (validUntil == null || instant.isBefore(validUntil));
    }
}
