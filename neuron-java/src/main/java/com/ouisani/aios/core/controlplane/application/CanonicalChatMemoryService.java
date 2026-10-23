package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryAccessContext;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Canonical memory boundary for the legacy {@code /api/chat} entry.
 *
 * <p>The old Chat route remains a transport and LLM streaming adapter, but
 * once this service is injected it cannot use the process-wide
 * {@code MemoryLifecycleRuntime}/{@code VersionedMemoryStore} as a fallback.
 * A Chat turn must carry an authenticated principal, an organization, a
 * durable Run, an AgentInstance and a server-created turn id.  Memory bodies
 * are represented by references; this service writes only canonical metadata
 * and a redacted, digest-only summary.</p>
 */
public final class CanonicalChatMemoryService {

    private static final int MAX_RECALL_RECORDS = 8;
    private static final int MAX_SUMMARY_LENGTH = 2_000;

    private final MemoryGovernanceService memory;
    private final EvidenceRepository evidence;
    private final Clock clock;

    public CanonicalChatMemoryService(MemoryGovernanceService memory,
                                      ArtifactEvidenceApplicationService evidence,
                                      Clock clock) {
        this(memory, Objects.requireNonNull(evidence,
                "artifact/evidence service must not be null").evidenceRepository(), clock);
    }

    public CanonicalChatMemoryService(MemoryGovernanceService memory,
                                      EvidenceRepository evidence,
                                      Clock clock) {
        this.memory = Objects.requireNonNull(memory, "memory governance service must not be null");
        this.evidence = Objects.requireNonNull(evidence, "evidence repository must not be null");
        this.clock = Objects.requireNonNull(clock, "chat memory clock must not be null");
    }

    /**
     * Reads only visible canonical metadata in the requested organization and
     * Run scope.  No legacy provider or body connector is consulted here.
     */
    public ReadResult recall(Request request) {
        ResolvedContext context = resolve(request);
        if (context == null) {
            return ReadResult.denied("CHAT_CANONICAL_CONTEXT_REQUIRED");
        }
        if (!runExists(context)) {
            return ReadResult.denied("CHAT_RUN_SCOPE_INVALID");
        }

        try {
            MemoryAccessContext access = new MemoryAccessContext(
                    context.organizationId(), context.principalId(), Set.of(),
                    Set.of(context.runId()), Set.of());
            List<MemoryRecord> records = memory.list(access, "chat").stream()
                    .limit(MAX_RECALL_RECORDS)
                    .toList();
            return new ReadResult(Outcome.ALLOWED, "CHAT_MEMORY_READ_ALLOWED",
                    formatContext(records), records.stream().map(MemoryRecord::memoryId).toList());
        } catch (RuntimeException failure) {
            // Memory is optional prompt context.  The failure is structured
            // and the caller must not retry through the legacy global store.
            return ReadResult.denied("CHAT_MEMORY_READ_FAILED");
        }
    }

    /** Capture a successful turn as one idempotent RUN-scoped candidate. */
    public CaptureResult captureCompleted(Turn turn) {
        return capture(turn, "COMPLETED", null);
    }

    /** Capture bounded failure metadata without persisting Throwable text. */
    public CaptureResult captureFailed(Turn turn, String reasonCode) {
        return capture(turn, "FAILED", normalizeReason(reasonCode));
    }

    private CaptureResult capture(Turn turn, String kind, String reasonCode) {
        if (turn == null) return CaptureResult.denied("CHAT_TURN_REQUIRED");
        ResolvedContext context = resolve(turn.request());
        if (context == null) {
            return CaptureResult.denied("CHAT_CANONICAL_CONTEXT_REQUIRED");
        }
        if (!runExists(context)) {
            return CaptureResult.denied("CHAT_RUN_SCOPE_INVALID");
        }

        String scopeKey = context.organizationId().value() + "\u0000"
                + context.runId().value() + "\u0000" + context.turnId().value();
        String digest = sha256(scopeKey);
        StableId memoryId = new StableId("memory-chat-" + digest);
        StableId sourceRef = new StableId("chat-turn-" + digest);
        String contentRef = "chat-turn-ref:" + digest;
        Instant now = clock.instant();
        String summary = digestSummary(turn.userMessage(), turn.assistantResponse(), kind,
                reasonCode);

        MemoryGovernanceService.ProposalResult proposal;
        try {
            proposal = memory.propose(new MemoryGovernanceService.MemoryWriteRequest(
                    memoryId, context.organizationId(), MemoryScope.RUN,
                    context.principalId(), context.runId(), List.of(sourceRef), contentRef,
                    summary, "chat", context.agentInstanceId(), now, null, null, 1.0));
        } catch (RuntimeException failure) {
            return CaptureResult.rejected("CHAT_MEMORY_WRITE_REJECTED");
        }
        if (proposal.record() == null) {
            return CaptureResult.rejected(proposal.code());
        }

        StableId evidenceId = new StableId("evidence-chat-"
                + sha256(digest + "\u0000" + kind));
        EvidenceRecord evidenceRecord = new EvidenceRecord(
                evidenceId, context.organizationId(), context.runId(),
                null, null, null, null, null, null, null, proposal.record().memoryId(),
                "LEGACY_CHAT_MEMORY_" + kind,
                "chat memory metadata;memoryId=" + proposal.record().memoryId().value()
                + ";sourceRef=" + sourceRef.value()
                        + ";principal=" + context.principalId().value()
                        + ";agentInstance=" + context.agentInstanceId().value()
                        + ";turnDigest=sha256:" + digest
                        + (reasonCode == null ? "" : ";reason=" + reasonCode),
                now);

        try {
            EvidenceRecord stored = evidence.find(context.organizationId(), evidenceId)
                    .orElse(null);
            if (stored == null) {
                if (evidence.findAny(evidenceId).isPresent()) {
                    return new CaptureResult(Outcome.SCOPE_DENIED,
                            "CHAT_EVIDENCE_SCOPE_DENIED", proposal.record(), null);
                }
                stored = evidence.insert(evidenceRecord);
            } else if (!stored.equals(evidenceRecord)) {
                return new CaptureResult(Outcome.REJECTED,
                        "CHAT_EVIDENCE_CONFLICT", proposal.record(), null);
            }
            Outcome outcome = proposal.outcome() == MemoryGovernanceService.Outcome.IDEMPOTENT
                    ? Outcome.IDEMPOTENT : Outcome.CAPTURED;
            return new CaptureResult(outcome,
                    outcome == Outcome.IDEMPOTENT
                            ? "CHAT_MEMORY_IDEMPOTENT" : "CHAT_MEMORY_CAPTURED",
                    proposal.record(), stored);
        } catch (RuntimeException failure) {
            // The metadata record remains queryable, but this call cannot
            // claim a complete capture until its scoped Evidence is present.
            return new CaptureResult(Outcome.EVIDENCE_GAP,
                    "CHAT_EVIDENCE_WRITE_FAILED", proposal.record(), null);
        }
    }

    private boolean runExists(ResolvedContext context) {
        try {
            return evidence.runExistsInScope(context.organizationId(), context.runId());
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static String formatContext(List<MemoryRecord> records) {
        if (records == null || records.isEmpty()) return "";
        StringJoiner result = new StringJoiner("\n");
        for (MemoryRecord record : records) {
            String summary = EvidenceSanitizer.redact(record.summary());
            String line = "[canonical-memory id=" + record.memoryId().value()
                    + ";version=" + record.version()
                    + ";scope=" + record.scope().name()
                    + ";summary=" + summary + "]";
            result.add(line.length() > MAX_SUMMARY_LENGTH
                    ? line.substring(0, MAX_SUMMARY_LENGTH) : line);
        }
        return result.toString();
    }

    private static String digestSummary(String userMessage, String assistantResponse,
                                        String kind, String reasonCode) {
        String user = userMessage == null ? "" : userMessage;
        String assistant = assistantResponse == null ? "" : assistantResponse;
        return "chat turn metadata;kind=" + kind
                + ";userDigest=sha256:" + sha256(user)
                + ";assistantDigest=sha256:" + sha256(assistant)
                + ";userChars=" + user.length()
                + ";assistantChars=" + assistant.length()
                + (reasonCode == null ? "" : ";reason=" + reasonCode);
    }

    private static ResolvedContext resolve(Request request) {
        if (request == null || blank(request.organizationId()) || blank(request.runId())
                || blank(request.principalId()) || blank(request.agentInstanceId())
                || blank(request.turnId())) return null;
        try {
            return new ResolvedContext(new StableId(request.organizationId()),
                    new StableId(request.runId()), new StableId(request.principalId()),
                    new StableId(request.agentInstanceId()), new StableId(request.turnId()));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String normalizeReason(String reasonCode) {
        if (reasonCode == null || reasonCode.isBlank()) return "CHAT_TURN_FAILED";
        String normalized = reasonCode.trim().replaceAll("[^A-Za-z0-9_]+", "_");
        if (normalized.isBlank()) return "CHAT_TURN_FAILED";
        return normalized.length() > 80 ? normalized.substring(0, 80) : normalized;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }

    public record Request(String organizationId, String runId, String principalId,
                          String agentInstanceId, String turnId, String query) {
    }

    public record Turn(Request request, String userMessage, String assistantResponse) {
        public Turn {
            Objects.requireNonNull(request, "chat memory request must not be null");
        }
    }

    public record ReadResult(Outcome outcome, String code, String context,
                             List<StableId> memoryIds) {
        public ReadResult {
            outcome = Objects.requireNonNull(outcome);
            code = Objects.requireNonNull(code);
            context = context == null ? "" : context;
            memoryIds = memoryIds == null ? List.of() : List.copyOf(memoryIds);
        }

        private static ReadResult denied(String code) {
            return new ReadResult(Outcome.DENIED, code, "", List.of());
        }
    }

    public record CaptureResult(Outcome outcome, String code, MemoryRecord record,
                                EvidenceRecord evidence) {
        public CaptureResult {
            outcome = Objects.requireNonNull(outcome);
            code = Objects.requireNonNull(code);
        }

        private static CaptureResult denied(String code) {
            return new CaptureResult(Outcome.DENIED, code, null, null);
        }

        private static CaptureResult rejected(String code) {
            return new CaptureResult(Outcome.REJECTED, code, null, null);
        }
    }

    public enum Outcome {
        ALLOWED,
        CAPTURED,
        IDEMPOTENT,
        DENIED,
        SCOPE_DENIED,
        EVIDENCE_GAP,
        REJECTED
    }

    private record ResolvedContext(StableId organizationId, StableId runId,
                                   StableId principalId, StableId agentInstanceId,
                                   StableId turnId) {
    }
}
