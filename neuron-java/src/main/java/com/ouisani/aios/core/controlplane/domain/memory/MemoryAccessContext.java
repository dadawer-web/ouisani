package com.ouisani.aios.core.controlplane.domain.memory;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;
import java.util.Set;

/**
 * Explicit read authority for a Memory query.  Organization scope is always
 * checked first; no grant can cross that boundary.
 */
public record MemoryAccessContext(
        StableId organizationId,
        StableId principalId,
        Set<StableId> roleMemberships,
        Set<StableId> runMemberships,
        Set<StableId> explicitlyGrantedMemoryIds) {

    public MemoryAccessContext {
        organizationId = Objects.requireNonNull(organizationId, "access organization id must not be null");
        principalId = Objects.requireNonNull(principalId, "access principal id must not be null");
        roleMemberships = immutable(roleMemberships);
        runMemberships = immutable(runMemberships);
        explicitlyGrantedMemoryIds = immutable(explicitlyGrantedMemoryIds);
    }

    public boolean mayRead(MemoryRecord record) {
        Objects.requireNonNull(record, "memory record must not be null");
        if (!organizationId.equals(record.organizationId())) return false;
        if (explicitlyGrantedMemoryIds.contains(record.memoryId())) return true;
        return switch (record.scope()) {
            case PRIVATE -> principalId.equals(record.ownerId());
            case ROLE -> record.subjectId() != null && roleMemberships.contains(record.subjectId());
            case ORGANIZATION -> true;
            case RUN -> record.subjectId() != null && runMemberships.contains(record.subjectId());
        };
    }

    private static Set<StableId> immutable(Set<StableId> values) {
        return values == null ? Set.of() : Set.copyOf(values);
    }
}
