package com.ouisani.aios.core.controlplane.domain.memory;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Immutable metadata fact for one version of a governed memory.
 *
 * <p>The body is deliberately not present here.  {@code contentRef} points
 * at an injected content provider and {@code sourceRefs} preserve provenance
 * without copying artifacts, logs, secrets or vector payloads into SQLite.</p>
 */
public record MemoryRecord(
        StableId memoryId,
        long version,
        StableId organizationId,
        MemoryScope scope,
        StableId ownerId,
        StableId subjectId,
        List<StableId> sourceRefs,
        String contentRef,
        String summary,
        String classification,
        StableId createdByAgentInstanceId,
        Instant createdAt,
        Instant expiresAt,
        MemoryStatus status,
        StableId supersedes,
        double confidence) {

    public MemoryRecord {
        memoryId = Objects.requireNonNull(memoryId, "memory id must not be null");
        if (version < 1) throw new IllegalArgumentException("memory version must be positive");
        organizationId = Objects.requireNonNull(organizationId,
                "memory organization id must not be null");
        scope = Objects.requireNonNull(scope, "memory scope must not be null");
        if (scope == MemoryScope.PRIVATE && ownerId == null) {
            throw new IllegalArgumentException("PRIVATE memory requires an owner");
        }
        if ((scope == MemoryScope.ROLE || scope == MemoryScope.RUN) && subjectId == null) {
            throw new IllegalArgumentException(scope + " memory requires a subject");
        }
        if (scope == MemoryScope.ORGANIZATION && subjectId != null
                && !organizationId.equals(subjectId)) {
            throw new IllegalArgumentException("organization memory subject must match organization");
        }
        sourceRefs = immutableIds(sourceRefs, "memory source reference");
        if (sourceRefs.isEmpty()) {
            throw new IllegalArgumentException("memory must retain at least one source reference");
        }
        contentRef = requiredText(contentRef, "memory content reference", 512);
        summary = requiredText(summary, "memory summary", 2_000);
        classification = requiredText(classification, "memory classification", 128);
        createdByAgentInstanceId = Objects.requireNonNull(createdByAgentInstanceId,
                "memory creator agent instance id must not be null");
        createdAt = Objects.requireNonNull(createdAt, "memory createdAt must not be null");
        if (expiresAt != null && !expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("memory expiry must be after createdAt");
        }
        status = Objects.requireNonNull(status, "memory status must not be null");
        if (supersedes != null && supersedes.equals(memoryId) && version == 1) {
            throw new IllegalArgumentException("first memory version cannot supersede itself");
        }
        if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("memory confidence must be in [0.0, 1.0]");
        }
    }

    public MemoryRecord withVersionAndStatus(long nextVersion, MemoryScope nextScope,
                                             StableId nextSubject, MemoryStatus nextStatus,
                                             StableId nextSupersedes) {
        return new MemoryRecord(memoryId, nextVersion, organizationId, nextScope, ownerId,
                nextSubject, sourceRefs, contentRef, summary, classification,
                createdByAgentInstanceId, createdAt, expiresAt, nextStatus,
                nextSupersedes, confidence);
    }

    public MemoryRecord withStatus(MemoryStatus nextStatus) {
        return new MemoryRecord(memoryId, version, organizationId, scope, ownerId, subjectId,
                sourceRefs, contentRef, summary, classification, createdByAgentInstanceId,
                createdAt, expiresAt, nextStatus, supersedes, confidence);
    }

    public boolean expiredAt(Instant now) {
        Objects.requireNonNull(now, "memory time must not be null");
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    private static List<StableId> immutableIds(List<StableId> values, String field) {
        if (values == null) return List.of();
        LinkedHashSet<StableId> unique = new LinkedHashSet<>();
        for (StableId value : values) unique.add(Objects.requireNonNull(value, field + " must not be null"));
        return List.copyOf(unique);
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        if (result.length() > maxLength) throw new IllegalArgumentException(field + " is too long");
        return result;
    }
}
