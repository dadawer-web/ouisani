package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryAccessContext;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryContentProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryIndexProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyDecision;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryPolicyPort;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryResolutionTask;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryStatus;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Application boundary for organization-scoped governed memory.
 *
 * <p>Every write is a candidate first.  Promotion, read authorization and
 * tombstoning are explicit operations.  Metadata is written through the
 * durable repository; body storage and vector/index operations are injected
 * ports and therefore cannot silently become a second fact source.</p>
 */
public final class MemoryGovernanceService {

    private final MemoryMetadataRepository metadata;
    private final MemoryContentProvider content;
    private final MemoryIndexProvider index;
    private final MemoryPolicyPort policy;
    private final Clock clock;

    public MemoryGovernanceService(SqliteConnectionFactory database,
                                   MemoryContentProvider content,
                                   MemoryIndexProvider index,
                                   MemoryPolicyPort policy,
                                   Clock clock) {
        this(new MemoryMetadataRepository(database, content.providerName(), index.providerName()),
                content, index, policy, clock);
    }

    public MemoryGovernanceService(MemoryMetadataRepository metadata,
                                   MemoryContentProvider content,
                                   MemoryIndexProvider index,
                                   MemoryPolicyPort policy,
                                   Clock clock) {
        this.metadata = Objects.requireNonNull(metadata, "memory metadata repository must not be null");
        this.content = Objects.requireNonNull(content, "memory content provider must not be null");
        this.index = Objects.requireNonNull(index, "memory index provider must not be null");
        this.policy = Objects.requireNonNull(policy, "memory policy port must not be null");
        this.clock = Objects.requireNonNull(clock, "memory clock must not be null");
    }

    /**
     * Agent writes are always persisted as CANDIDATE.  A caller cannot use a
     * requested scope/status to self-promote an organization memory.
     */
    public ProposalResult propose(MemoryWriteRequest request) {
        Objects.requireNonNull(request, "memory write request must not be null");
        Instant now = request.createdAt() == null ? clock.instant() : request.createdAt();
        try {
            MemoryRecord current = metadata.findCurrent(request.organizationId(), request.memoryId())
                    .orElse(null);
            if (current != null && sameProposal(current, request)) {
                MemoryResolutionTask existingTask = metadata.openResolutionTasks(request.organizationId())
                        .stream()
                        .filter(task -> task.memoryId().equals(request.memoryId()))
                        .findFirst().orElse(null);
                return new ProposalResult(Outcome.IDEMPOTENT, "MEMORY_PROPOSAL_IDEMPOTENT",
                        current, existingTask);
            }
            if (current != null && (current.status() == MemoryStatus.TOMBSTONED
                    || current.status() == MemoryStatus.TOMBSTONE_INDEX_PENDING)) {
                return rejected("MEMORY_TOMBSTONED", current);
            }
            if (request.supersedes() != null
                    && !request.supersedes().equals(request.memoryId())) {
                return new ProposalResult(Outcome.REJECTED, "MEMORY_SUPERSEDES_MISMATCH",
                        null, null);
            }
            long nextVersion = current == null ? 1L : current.version() + 1L;
            boolean explicitSuccessor = current != null && request.supersedes() != null;
            MemoryStatus status = explicitSuccessor || current == null
                    ? MemoryStatus.CANDIDATE : MemoryStatus.CONFLICTED;
            MemoryRecord candidate = new MemoryRecord(request.memoryId(), nextVersion,
                    request.organizationId(), request.scope(), request.ownerId(), request.subjectId(),
                    request.sourceRefs(), request.contentRef(), request.summary(),
                    request.classification(), request.createdByAgentInstanceId(), now,
                    request.expiresAt(), status, request.supersedes(), request.confidence());

            content.retain(candidate.contentRef());
            MemoryResolutionTask task = null;
            if (current != null && !explicitSuccessor) {
                task = new MemoryResolutionTask(new StableId("memory-resolution-" + UUID.randomUUID()),
                        candidate.organizationId(), candidate.memoryId(), current.version(),
                        candidate.version(), "OPEN", now, null, null);
            }
            MemoryMetadataRepository.MemoryAudit audit = audit(candidate,
                    task == null ? "CANDIDATE_CREATED" : "CONFLICT_RECORDED",
                    request.createdByAgentInstanceId(), null,
                    task == null ? "agent-write=candidate;scope=" + candidate.scope().name()
                            : "conflict=preserved-two-sources;resolution-task=" + task.taskId().value(),
                    now);
            if (explicitSuccessor) {
                metadata.insertSuccessor(candidate, current, MemoryStatus.SUPERSEDED, null, audit);
            } else {
                metadata.insert(candidate, current != null ? current : null, task, audit);
            }
            IndexResult indexResult = indexUpsert(candidate);
            return new ProposalResult(task == null ? Outcome.CREATED : Outcome.CONFLICT,
                    task == null ? indexResult.code() : "MEMORY_CONFLICT_REQUIRES_RESOLUTION",
                    candidate, task);
        } catch (MemoryMetadataRepository.RepositoryException failure) {
            return new ProposalResult(Outcome.REJECTED, failure.code(), null, null);
        } catch (RuntimeException failure) {
            // Provider failures are not allowed to create a partial candidate.
            return new ProposalResult(Outcome.REJECTED, "MEMORY_CONTENT_PROVIDER_REJECTED",
                    null, null);
        }
    }

    /**
     * Stores a real UTF-8 body through the injected content provider and then
     * creates the normal candidate metadata fact.  The metadata API continues
     * to accept references for external providers; this method is the explicit
     * local-content path and never places the body in SQLite or an event.
     */
    public ProposalResult proposeText(MemoryWriteRequest request, String content) {
        Objects.requireNonNull(request, "memory write request must not be null");
        Objects.requireNonNull(content, "memory content must not be null");
        if (!(this.content instanceof FileMemoryContentProvider fileProvider)) {
            return new ProposalResult(Outcome.REJECTED, "MEMORY_CONTENT_PROVIDER_NOT_WRITABLE",
                    null, null);
        }
        String contentRef = fileProvider.storeText(request.organizationId(), request.memoryId(), content);
        return propose(new MemoryWriteRequest(request.memoryId(), request.organizationId(), request.scope(),
                request.ownerId(), request.subjectId(), request.sourceRefs(), contentRef,
                request.summary(), request.classification(), request.createdByAgentInstanceId(),
                request.createdAt(), request.expiresAt(), request.supersedes(), request.confidence()));
    }

    /** Read one current version after an organization-first authorization check. */
    public ReadResult read(MemoryAccessContext access, StableId memoryId) {
        Objects.requireNonNull(access, "memory access context must not be null");
        Objects.requireNonNull(memoryId, "memory id must not be null");
        metadata.expireDue(access.organizationId(), clock.instant());
        Optional<MemoryRecord> scoped = metadata.findCurrent(access.organizationId(), memoryId);
        if (scoped.isEmpty()) {
            if (metadata.findAny(memoryId).isPresent()) {
                return new ReadResult(Outcome.SCOPE_DENIED, "MEMORY_ORGANIZATION_SCOPE_DENIED", null);
            }
            return new ReadResult(Outcome.NOT_FOUND, "MEMORY_NOT_FOUND", null);
        }
        MemoryRecord record = scoped.get();
        if (!access.mayRead(record)) {
            return new ReadResult(Outcome.DENIED, "MEMORY_READ_DENIED", null);
        }
        if (!record.status().visibleByDefault()) {
            return new ReadResult(Outcome.NOT_FOUND, "MEMORY_NOT_ACTIVE", null);
        }
        return new ReadResult(Outcome.OK, "MEMORY_READ_ALLOWED", record);
    }

    /** List current records; filtering is done after the repository scope predicate. */
    public List<MemoryRecord> list(MemoryAccessContext access, String classification) {
        Objects.requireNonNull(access, "memory access context must not be null");
        metadata.expireDue(access.organizationId(), clock.instant());
        return metadata.listCurrent(access.organizationId(), classification).stream()
                .filter(access::mayRead)
                .filter(record -> record.status().visibleByDefault())
                .toList();
    }

    /** Promote a candidate only after an injected, auditable policy decision. */
    public PromotionResult promote(MemoryAccessContext access, StableId memoryId,
                                   long candidateVersion, MemoryScope targetScope,
                                   StableId targetSubject) {
        Objects.requireNonNull(access, "memory access context must not be null");
        Objects.requireNonNull(memoryId, "memory id must not be null");
        Objects.requireNonNull(targetScope, "memory promotion scope must not be null");
        if (!targetScope.canBePromotedTo()) {
            return new PromotionResult(Outcome.REJECTED, "MEMORY_PROMOTION_SCOPE_INVALID", null, null);
        }
        if (targetScope == MemoryScope.ROLE && targetSubject == null) {
            return new PromotionResult(Outcome.REJECTED,
                    "MEMORY_PROMOTION_SUBJECT_REQUIRED", null, null);
        }
        if (targetScope == MemoryScope.ORGANIZATION && targetSubject != null
                && !access.organizationId().equals(targetSubject)) {
            return new PromotionResult(Outcome.REJECTED,
                    "MEMORY_PROMOTION_SCOPE_MISMATCH", null, null);
        }
        MemoryRecord candidate = metadata.find(access.organizationId(), memoryId, candidateVersion)
                .orElse(null);
        if (candidate == null) {
            return new PromotionResult(Outcome.NOT_FOUND, "MEMORY_CANDIDATE_NOT_FOUND", null, null);
        }
        if (!access.mayRead(candidate)) {
            return new PromotionResult(Outcome.DENIED, "MEMORY_PROMOTION_ACTOR_DENIED", null, null);
        }
        if (candidate.status() != MemoryStatus.CANDIDATE) {
            return new PromotionResult(Outcome.REJECTED,
                    "MEMORY_PROMOTION_REQUIRES_CANDIDATE", null, null);
        }
        Instant now = clock.instant();
        MemoryPolicyDecision decision = policy.authorizePromotion(candidate, targetScope,
                access.principalId(), now);
        MemoryMetadataRepository.MemoryAudit decisionAudit = audit(candidate,
                decision.allowed() ? "PROMOTION_ALLOWED" : "PROMOTION_DENIED",
                access.principalId(), decision.decisionId(), decision.code(), now);
        if (!decision.allowed()) {
            metadata.audit(decisionAudit);
            return new PromotionResult(Outcome.DENIED, decision.code(), null, decision);
        }
        StableId subject = targetScope == MemoryScope.ORGANIZATION
                ? candidate.organizationId() : targetSubject;
        try {
            MemoryRecord promoted = new MemoryRecord(candidate.memoryId(), candidate.version() + 1,
                    candidate.organizationId(), targetScope, candidate.ownerId(), subject,
                    candidate.sourceRefs(), candidate.contentRef(), candidate.summary(),
                    candidate.classification(), candidate.createdByAgentInstanceId(), now,
                    candidate.expiresAt(), MemoryStatus.ACTIVE, candidate.memoryId(), candidate.confidence());
            metadata.promote(candidate, promoted, decisionAudit);
            IndexResult indexResult = indexUpsert(promoted);
            return new PromotionResult(Outcome.CREATED, indexResult.code(), promoted, decision);
        } catch (MemoryMetadataRepository.RepositoryException failure) {
            return new PromotionResult(Outcome.REJECTED, failure.code(), null, decision);
        } catch (RuntimeException failure) {
            return new PromotionResult(Outcome.REJECTED, "MEMORY_INDEX_WRITE_FAILED", null, decision);
        }
    }

    /**
     * Explicit conflict resolution.  It produces a new ACTIVE version and
     * closes the task; the two original source versions stay queryable in
     * history and audit.
     */
    public ResolutionResult resolve(MemoryAccessContext access, StableId taskId,
                                    long selectedVersion) {
        Objects.requireNonNull(access, "memory access context must not be null");
        Objects.requireNonNull(taskId, "memory resolution task id must not be null");
        MemoryResolutionTask task = metadata.openResolutionTasks(access.organizationId()).stream()
                .filter(value -> value.taskId().equals(taskId))
                .findFirst().orElse(null);
        if (task == null) return new ResolutionResult(Outcome.NOT_FOUND,
                "MEMORY_RESOLUTION_TASK_NOT_FOUND", null);
        MemoryRecord selected = metadata.find(access.organizationId(), task.memoryId(), selectedVersion)
                .orElse(null);
        if (selected == null || !access.mayRead(selected)
                || (selectedVersion != task.leftVersion() && selectedVersion != task.rightVersion())) {
            return new ResolutionResult(Outcome.DENIED, "MEMORY_RESOLUTION_SOURCE_DENIED", null);
        }
        MemoryPolicyDecision decision = policy.authorizePromotion(selected, selected.scope(),
                access.principalId(), clock.instant());
        if (!decision.allowed()) {
            metadata.audit(audit(selected, "CONFLICT_RESOLUTION_DENIED", access.principalId(),
                    decision.decisionId(), decision.code(), clock.instant()));
            return new ResolutionResult(Outcome.DENIED, decision.code(), null);
        }
        Instant now = clock.instant();
        MemoryRecord resolved = new MemoryRecord(selected.memoryId(),
                Math.max(task.leftVersion(), task.rightVersion()) + 1,
                selected.organizationId(), selected.scope(), selected.ownerId(), selected.subjectId(),
                selected.sourceRefs(), selected.contentRef(), selected.summary(),
                selected.classification(), selected.createdByAgentInstanceId(), now,
                selected.expiresAt(), MemoryStatus.ACTIVE, selected.memoryId(), selected.confidence());
        try {
            metadata.resolveConflict(task, selected, resolved,
                    audit(resolved, "CONFLICT_RESOLVED", access.principalId(), decision.decisionId(),
                            "selected-version=" + selectedVersion, now));
            IndexResult indexResult = indexUpsert(resolved);
            return new ResolutionResult(Outcome.CREATED, indexResult.code(), resolved);
        } catch (MemoryMetadataRepository.RepositoryException failure) {
            return new ResolutionResult(Outcome.REJECTED, failure.code(), null);
        } catch (RuntimeException failure) {
            return new ResolutionResult(Outcome.REJECTED, "MEMORY_INDEX_WRITE_FAILED", null);
        }
    }

    /** Tombstone metadata first; an index failure remains durably visible. */
    public DeleteResult delete(MemoryAccessContext access, StableId memoryId) {
        Objects.requireNonNull(access, "memory access context must not be null");
        Objects.requireNonNull(memoryId, "memory id must not be null");
        MemoryRecord current = metadata.findCurrent(access.organizationId(), memoryId).orElse(null);
        if (current == null) {
            if (metadata.findAny(memoryId).isPresent()) {
                return new DeleteResult(Outcome.SCOPE_DENIED, "MEMORY_ORGANIZATION_SCOPE_DENIED", null);
            }
            return new DeleteResult(Outcome.NOT_FOUND, "MEMORY_NOT_FOUND", null);
        }
        if (!access.mayRead(current)) {
            return new DeleteResult(Outcome.DENIED, "MEMORY_DELETE_ACTOR_DENIED", null);
        }
        Instant now = clock.instant();
        MemoryPolicyDecision decision = policy.authorizeDelete(current, access.principalId(), now);
        if (!decision.allowed()) {
            metadata.audit(audit(current, "DELETE_DENIED", access.principalId(), decision.decisionId(),
                    decision.code(), now));
            return new DeleteResult(Outcome.DENIED, decision.code(), decision);
        }
        MemoryRecord pending;
        try {
            pending = metadata.markTombstone(current, "TOMBSTONE_PENDING",
                    audit(current, "TOMBSTONE_PENDING", access.principalId(), decision.decisionId(),
                            "retention=tombstone;index=delete-pending", now));
        } catch (MemoryMetadataRepository.RepositoryException failure) {
            return new DeleteResult(Outcome.REJECTED, failure.code(), decision);
        }
        boolean complete = true;
        try {
            content.tombstone(current.contentRef());
        } catch (RuntimeException failure) {
            complete = false;
        }
        try {
            index.remove(current);
        } catch (RuntimeException failure) {
            complete = false;
        }
        MemoryRecord result = metadata.finishTombstone(pending, complete,
                audit(pending, complete ? "TOMBSTONE_COMPLETED" : "TOMBSTONE_INCOMPLETE",
                        access.principalId(), decision.decisionId(),
                        complete ? "content-and-index=removed" : "content-or-index=removal-failed", now));
        return new DeleteResult(complete ? Outcome.DELETED : Outcome.PARTIAL,
                complete ? "MEMORY_TOMBSTONED" : "MEMORY_INDEX_DELETE_FAILED", result);
    }

    public int expire(StableId organizationId) {
        return metadata.expireDue(organizationId, clock.instant());
    }

    public List<MemoryResolutionTask> openResolutionTasks(StableId organizationId) {
        return metadata.openResolutionTasks(organizationId);
    }

    public List<MemoryMetadataRepository.MemoryAudit> auditTrail(StableId organizationId,
                                                                  StableId memoryId) {
        return metadata.auditTrail(organizationId, memoryId);
    }

    public String contentProviderName() {
        return content.providerName();
    }

    public String indexProviderName() {
        return index.providerName();
    }

    /** Diagnostic only: missing external body connectors remain visible. */
    public String contentVerificationStatus(String contentRef) {
        return content.verificationStatus(contentRef);
    }

    public MemoryMetadataRepository metadataRepository() {
        return metadata;
    }

    private IndexResult indexUpsert(MemoryRecord record) {
        try {
            index.upsert(record);
            metadata.markIndexState(record, "INDEXED");
            return new IndexResult("MEMORY_INDEXED");
        } catch (RuntimeException failure) {
            metadata.markIndexState(record, "FAILED");
            return new IndexResult("MEMORY_INDEX_WRITE_FAILED");
        }
    }

    private static boolean sameProposal(MemoryRecord current, MemoryWriteRequest request) {
        return current.contentRef().equals(request.contentRef())
                && current.summary().equals(request.summary())
                && current.scope() == request.scope()
                && Objects.equals(current.ownerId(), request.ownerId())
                && Objects.equals(current.subjectId(), request.subjectId())
                && current.sourceRefs().equals(request.sourceRefs())
                && current.classification().equals(request.classification())
                && current.createdByAgentInstanceId().equals(request.createdByAgentInstanceId())
                && Objects.equals(current.expiresAt(), request.expiresAt())
                && Objects.equals(current.supersedes(), request.supersedes())
                && current.confidence() == request.confidence();
    }

    private static MemoryMetadataRepository.MemoryAudit audit(MemoryRecord record, String type,
                                                               StableId actor, StableId decision,
                                                               String detail, Instant at) {
        return new MemoryMetadataRepository.MemoryAudit(
                new StableId("memory-audit-" + UUID.randomUUID()), record.organizationId(),
                record.memoryId(), record.version(), type, actor, decision, detail, at);
    }

    private static ProposalResult rejected(String code, MemoryRecord record) {
        return new ProposalResult(Outcome.REJECTED, code, record, null);
    }

    private record IndexResult(String code) {
    }

    public enum Outcome {
        CREATED,
        IDEMPOTENT,
        CONFLICT,
        OK,
        DELETED,
        PARTIAL,
        DENIED,
        SCOPE_DENIED,
        NOT_FOUND,
        REJECTED
    }

    public record MemoryWriteRequest(StableId memoryId, StableId organizationId,
                                     MemoryScope scope, StableId ownerId, StableId subjectId,
                                     List<StableId> sourceRefs, String contentRef, String summary,
                                     String classification, StableId createdByAgentInstanceId,
                                     Instant createdAt, Instant expiresAt, StableId supersedes,
                                     double confidence) {
        public MemoryWriteRequest {
            memoryId = Objects.requireNonNull(memoryId, "memory id must not be null");
            organizationId = Objects.requireNonNull(organizationId,
                    "memory organization id must not be null");
            scope = Objects.requireNonNull(scope, "memory scope must not be null");
            sourceRefs = sourceRefs == null ? List.of() : List.copyOf(sourceRefs);
            contentRef = Objects.requireNonNull(contentRef, "memory content reference must not be null");
            summary = Objects.requireNonNull(summary, "memory summary must not be null");
            classification = Objects.requireNonNull(classification,
                    "memory classification must not be null");
            createdByAgentInstanceId = Objects.requireNonNull(createdByAgentInstanceId,
                    "memory creator must not be null");
        }
    }

    public record ProposalResult(Outcome outcome, String code, MemoryRecord record,
                                 MemoryResolutionTask resolutionTask) {
    }

    public record ReadResult(Outcome outcome, String code, MemoryRecord record) {
    }

    public record PromotionResult(Outcome outcome, String code, MemoryRecord record,
                                  MemoryPolicyDecision decision) {
    }

    public record ResolutionResult(Outcome outcome, String code, MemoryRecord record) {
    }

    public record DeleteResult(Outcome outcome, String code, Object detail) {
    }
}
