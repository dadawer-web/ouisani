package com.ouisani.aios.core.controlplane.domain.memory;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Auditable result of a memory promotion or destructive decision. */
public record MemoryPolicyDecision(StableId decisionId, boolean allowed, String code,
                                   StableId actorId, Instant decidedAt) {
    public MemoryPolicyDecision {
        decisionId = Objects.requireNonNull(decisionId, "memory decision id must not be null");
        code = Objects.requireNonNull(code, "memory decision code must not be null");
        if (code.isBlank() || !code.equals(code.trim())) {
            throw new IllegalArgumentException("memory decision code must not be blank or padded");
        }
        actorId = Objects.requireNonNull(actorId, "memory decision actor must not be null");
        decidedAt = Objects.requireNonNull(decidedAt, "memory decision time must not be null");
    }

    public static MemoryPolicyDecision deny(String code, StableId actorId, Instant now) {
        return new MemoryPolicyDecision(new StableId("memory-decision-" + java.util.UUID.randomUUID()),
                false, code, actorId, now);
    }
}
