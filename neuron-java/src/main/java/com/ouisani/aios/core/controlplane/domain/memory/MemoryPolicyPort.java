package com.ouisani.aios.core.controlplane.domain.memory;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;

/** Policy boundary for memory promotion and deletion; default is fail-closed. */
public interface MemoryPolicyPort {

    MemoryPolicyDecision authorizePromotion(MemoryRecord candidate, MemoryScope targetScope,
                                             StableId actorId, Instant now);

    MemoryPolicyDecision authorizeDelete(MemoryRecord record, StableId actorId, Instant now);

    static MemoryPolicyPort denyAll() {
        return new MemoryPolicyPort() {
            @Override
            public MemoryPolicyDecision authorizePromotion(MemoryRecord candidate,
                                                           MemoryScope targetScope,
                                                           StableId actorId, Instant now) {
                return MemoryPolicyDecision.deny("MEMORY_PROMOTION_POLICY_DENIED", actorId, now);
            }

            @Override
            public MemoryPolicyDecision authorizeDelete(MemoryRecord record, StableId actorId,
                                                        Instant now) {
                return MemoryPolicyDecision.deny("MEMORY_DELETE_POLICY_DENIED", actorId, now);
            }
        };
    }
}
