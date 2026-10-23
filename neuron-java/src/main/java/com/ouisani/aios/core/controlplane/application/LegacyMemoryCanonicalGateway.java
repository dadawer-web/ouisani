package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryAccessContext;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.memory.MemoryLayer;
import com.ouisani.aios.core.memory.providers.MemoryDomain;
import com.ouisani.aios.core.memory.providers.MemoryProvider;
import com.ouisani.aios.core.memory.providers.PersistentMemoryProvider;
import com.ouisani.aios.core.syscall.SyscallResponse;
import com.ouisani.aios.core.syscall.schema.MemoryPayload;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Transitional application adapter for the two exact legacy memory overloads:
 * {@code MemoryManager#processMemorySyscall(String, MemoryPayload)} and
 * {@code MemoryManager#processMemorySyscall(MemoryPayload)}.  Both overloads
 * converge on the same canonical context and body boundary.
 *
 * <p>The canonical service owns organization/run scope, lifecycle metadata and
 * provenance.  The old {@link MemoryProvider} is injected only as a body
 * connector because the legacy provider interface still owns memory text.  It
 * is never consulted to decide whether a record exists or whether it may be
 * read.  That decision is made from the canonical metadata service first.</p>
 *
 * <p>The legacy delete operation is deliberately refused here.  Its old
 * semantics clear an entire agent namespace and cannot be mapped safely to a
 * canonical memory id.  A later slice must provide a canonical-id/tombstone
 * command before deletion is enabled.</p>
 */
public final class LegacyMemoryCanonicalGateway {

    private static final String CLASSIFICATION = "legacy-memory-manager";
    private static final String SOURCE_PREFIX = "legacy-source-";
    private static final String MEMORY_PREFIX = "legacy-memory-";
    private static final String EVIDENCE_PREFIX = "legacy-memory-evidence-";
    private static final String BODY_SOURCE = "legacy-memory-manager";

    private final MemoryGovernanceService canonical;
    private final LegacyMemoryBodyPort body;
    private final EvidenceRepository evidence;
    private final Clock clock;
    private final Object writeLock = new Object();

    public LegacyMemoryCanonicalGateway(MemoryGovernanceService canonical,
                                        LegacyMemoryBodyPort body,
                                        EvidenceRepository evidence,
                                        Clock clock) {
        this.canonical = Objects.requireNonNull(canonical,
                "canonical memory service must not be null");
        this.body = Objects.requireNonNull(body, "legacy memory body port must not be null");
        this.evidence = Objects.requireNonNull(evidence,
                "memory evidence repository must not be null");
        this.clock = Objects.requireNonNull(clock, "memory clock must not be null");
    }

    /**
     * Builds the compatibility body connector around the explicitly selected
     * legacy provider.  The provider is never used as metadata authority.
     */
    public static LegacyMemoryBodyPort from(MemoryProvider provider) {
        Objects.requireNonNull(provider, "legacy memory provider must not be null");
        return new LegacyMemoryBodyPort() {
            @Override
            public boolean store(String namespace, String key, String content, Instant createdAt) {
                return provider.store(namespace, com.ouisani.aios.core.memory.providers.MemoryRecord.of(
                        key, content, BODY_SOURCE, createdAt.toEpochMilli(), 1.0,
                        MemoryDomain.AGENT, MemoryLayer.L0, 1L));
            }

            @Override
            public String retrieve(String namespace, String query) {
                return provider.retrieve(namespace, query);
            }

            @Override
            public boolean remove(String namespace, String key) {
                return provider instanceof PersistentMemoryProvider persistent
                        && persistent.deleteKey(namespace, key);
            }
        };
    }

    /**
     * Executes the exact old MemoryManager entry using the current signed IPC
     * context.  Missing tenant/run/agent identity is a hard denial; there is
     * no fallback to the old provider after this gateway has been mounted.
     */
    public SyscallResponse execute(String agentId, MemoryPayload payload) {
        if (payload == null) return SyscallResponse.fail("MEMORY_PAYLOAD_REQUIRED");
        RequestContext context = currentContext(agentId, payload.operation());
        if (context == null) return SyscallResponse.fail("MEMORY_CANONICAL_CONTEXT_REQUIRED");
        return execute(agentId, payload, context);
    }

    /**
     * Executes the legacy no-agent overload only when the signed/current IPC
     * context supplies the agent identity as well as Organization and Run.
     * The overload must not infer a default namespace from the process.
     */
    public SyscallResponse execute(MemoryPayload payload) {
        if (payload == null) return SyscallResponse.fail("MEMORY_PAYLOAD_REQUIRED");
        com.ouisani.aios.core.ipc.MemoryAccessContext current =
                com.ouisani.aios.core.ipc.MemoryAccessContext.current();
        if (current == null || !current.hasIdentity()) {
            return SyscallResponse.fail("MEMORY_CANONICAL_CONTEXT_REQUIRED");
        }
        return execute(current.agentId(), payload);
    }

    /**
     * Explicit application-boundary overload used by adapters and tests that
     * already possess an authenticated canonical context.
     */
    public SyscallResponse execute(String agentId, MemoryPayload payload,
                                   RequestContext context) {
        if (payload == null) return SyscallResponse.fail("MEMORY_PAYLOAD_REQUIRED");
        if (!validContext(agentId, context)) {
            return SyscallResponse.fail("MEMORY_CANONICAL_CONTEXT_INVALID");
        }
        try {
            if (!evidence.runExistsInScope(context.organizationId(), context.runId())) {
                return SyscallResponse.fail("MEMORY_RUN_SCOPE_INVALID");
            }
        } catch (RuntimeException failure) {
            return SyscallResponse.fail("MEMORY_RUN_SCOPE_INVALID");
        }

        return switch (payload.operation()) {
            case "store" -> store(context, payload.memoryContent());
            case "retrieve" -> retrieve(context, payload.query());
            case "delete" -> SyscallResponse.fail(
                    "MEMORY_DELETE_REQUIRES_CANONICAL_MEMORY_ID");
            default -> SyscallResponse.fail("MEMORY_OPERATION_REJECTED");
        };
    }

    private SyscallResponse store(RequestContext context, String content) {
        String contentDigest = sha256(content);
        String memoryIdentity = context.organizationId().value() + "\u0000"
                + context.runId().value() + "\u0000"
                + context.agentInstanceId().value() + "\u0000" + contentDigest;
        StableId memoryId = stable(MEMORY_PREFIX, sha256(memoryIdentity));
        StableId sourceRef = stable(SOURCE_PREFIX, sha256(
                context.organizationId().value() + "\u0000"
                        + context.runId().value() + "\u0000"
                        + context.agentInstanceId().value() + "\u0000"
                        + contentDigest));
        String namespace = bodyNamespace(context);
        String key = "canonical-" + contentDigest;
        Instant now = clock.instant();

        synchronized (writeLock) {
            final boolean bodyStored;
            try {
                bodyStored = body.store(namespace, key, content, now);
            } catch (RuntimeException failure) {
                return SyscallResponse.fail("MEMORY_BODY_STORE_FAILED");
            }
            if (!bodyStored) return SyscallResponse.fail("MEMORY_BODY_STORE_FAILED");

            MemoryGovernanceService.ProposalResult proposal;
            try {
                proposal = canonical.propose(new MemoryGovernanceService.MemoryWriteRequest(
                        memoryId, context.organizationId(), MemoryScope.RUN,
                        context.agentInstanceId(), context.runId(), List.of(sourceRef),
                        "legacy-memory://" + memoryId.value(),
                        "legacy MemoryManager store; contentDigest=sha256:" + contentDigest,
                        CLASSIFICATION, context.agentInstanceId(), now, null, null, 1.0));
            } catch (RuntimeException failure) {
                compensateBody(namespace, key);
                return SyscallResponse.fail("MEMORY_CANONICAL_WRITE_FAILED");
            }

            if (proposal.record() == null) {
                compensateBody(namespace, key);
                return SyscallResponse.fail(proposal.code());
            }
            if (!ensureEvidence(context, proposal.record(), sourceRef)) {
                return SyscallResponse.fail("MEMORY_EVIDENCE_WRITE_FAILED");
            }
            return SyscallResponse.committed("memoryId=" + proposal.record().memoryId().value()
                    + ";sourceRef=" + sourceRef.value()
                    + ";status=" + proposal.record().status().name()
                    + ";outcome=" + proposal.outcome().name());
        }
    }

    private SyscallResponse retrieve(RequestContext context, String query) {
        MemoryAccessContext access = new MemoryAccessContext(
                context.organizationId(), context.principalId(), Set.of(),
                Set.of(context.runId()), Set.of());
        List<MemoryRecord> visible;
        try {
            // No legacy body lookup is allowed until canonical metadata proves
            // that at least one current record is visible in this exact scope.
            visible = canonical.list(access, CLASSIFICATION);
        } catch (RuntimeException failure) {
            return SyscallResponse.fail("MEMORY_CANONICAL_READ_FAILED");
        }
        if (visible.isEmpty()) return SyscallResponse.ok("");

        try {
            String result = body.retrieve(bodyNamespace(context), query);
            return SyscallResponse.ok(result == null ? "" : result);
        } catch (RuntimeException failure) {
            return SyscallResponse.fail("MEMORY_BODY_RETRIEVE_FAILED");
        }
    }

    private boolean ensureEvidence(RequestContext context, MemoryRecord record,
                                   StableId sourceRef) {
        try {
            StableId evidenceId = stable(EVIDENCE_PREFIX,
                    sha256(context.organizationId().value() + "\u0000"
                            + context.runId().value() + "\u0000"
                            + record.memoryId().value()));
            if (evidence.find(context.organizationId(), evidenceId).isPresent()) return true;
            if (evidence.findAny(evidenceId).isPresent()) return false;
            EvidenceRecord value = new EvidenceRecord(
                    evidenceId, context.organizationId(), context.runId(),
                    null, null, null, null, null, null, null, record.memoryId(),
                    "LEGACY_MEMORY_CANONICAL_WRITE",
                    "canonical memory write; agent=" + context.agentInstanceId().value()
                            + ";sourceRef=" + sourceRef.value()
                            + ";contentDigest=" + digestFromSummary(record.summary()),
                    record.createdAt());
            evidence.insert(value);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private void compensateBody(String namespace, String key) {
        try {
            if (!body.remove(namespace, key)) {
                // The compatibility connector may be non-persistent.  Do not
                // hide this boundary limitation or claim a complete rollback.
            }
        } catch (RuntimeException ignored) {
            // The caller receives the canonical failure; no body detail is
            // surfaced because the old provider may contain sensitive text.
        }
    }

    private static RequestContext currentContext(String agentId, String operation) {
        com.ouisani.aios.core.ipc.MemoryAccessContext current =
                com.ouisani.aios.core.ipc.MemoryAccessContext.current();
        if (current == null || !current.hasIdentity()) return null;
        String tenant = current.effectiveTenantId();
        String workflow = current.effectiveWorkflowId();
        if (blank(agentId) || blank(tenant) || blank(workflow)
                || !agentId.equals(current.agentId())
                || !current.allowsNamespace("run", operation)) return null;
        try {
            return new RequestContext(new StableId(tenant), new StableId(workflow),
                    new StableId(agentId), new StableId(agentId));
        } catch (IllegalArgumentException invalidIdentity) {
            return null;
        }
    }

    private static boolean validContext(String agentId, RequestContext context) {
        if (blank(agentId) || context == null) return false;
        try {
            return new StableId(agentId).equals(context.agentInstanceId())
                    && context.agentInstanceId().equals(context.principalId());
        } catch (IllegalArgumentException invalidAgent) {
            return false;
        }
    }

    private static String bodyNamespace(RequestContext context) {
        return "legacy-canonical-memory/" + context.organizationId().value()
                + "/" + context.runId().value() + "/" + context.agentInstanceId().value();
    }

    private static StableId stable(String prefix, String digest) {
        return new StableId(prefix + digest);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private static String digestFromSummary(String summary) {
        String marker = "contentDigest=";
        int start = summary.indexOf(marker);
        return start < 0 ? "unavailable" : summary.substring(start + marker.length());
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /** Explicit body connector; it is not a metadata or authorization source. */
    public interface LegacyMemoryBodyPort {
        boolean store(String namespace, String key, String content, Instant createdAt);

        String retrieve(String namespace, String query);

        /** Best-effort compensation for a canonical proposal rejected after body write. */
        boolean remove(String namespace, String key);
    }

    /** Authenticated identity and Run scope supplied by the application boundary. */
    public record RequestContext(StableId organizationId, StableId runId,
                                 StableId agentInstanceId, StableId principalId) {
        public RequestContext {
            organizationId = Objects.requireNonNull(organizationId,
                    "memory organization id must not be null");
            runId = Objects.requireNonNull(runId, "memory run id must not be null");
            agentInstanceId = Objects.requireNonNull(agentInstanceId,
                    "memory agent instance id must not be null");
            principalId = Objects.requireNonNull(principalId,
                    "memory principal id must not be null");
        }
    }
}
