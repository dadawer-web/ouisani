package com.ouisani.aios.core.controlplane.domain.memory;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Durable human/agent decision required to resolve two conflicting sources. */
public record MemoryResolutionTask(
        StableId taskId,
        StableId organizationId,
        StableId memoryId,
        long leftVersion,
        long rightVersion,
        String status,
        Instant createdAt,
        StableId resolvedBy,
        Long selectedVersion) {

    public MemoryResolutionTask {
        taskId = Objects.requireNonNull(taskId, "memory resolution task id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "memory resolution organization id must not be null");
        memoryId = Objects.requireNonNull(memoryId, "memory resolution memory id must not be null");
        if (leftVersion < 1 || rightVersion < 1 || leftVersion == rightVersion) {
            throw new IllegalArgumentException("memory conflict versions must be distinct positive values");
        }
        status = Objects.requireNonNull(status, "memory resolution status must not be null");
        if (status.isBlank()) throw new IllegalArgumentException("memory resolution status must not be blank");
        createdAt = Objects.requireNonNull(createdAt, "memory resolution createdAt must not be null");
        if (selectedVersion != null && selectedVersion < 1) {
            throw new IllegalArgumentException("selected memory version must be positive");
        }
    }

    public boolean open() {
        return "OPEN".equals(status);
    }
}
