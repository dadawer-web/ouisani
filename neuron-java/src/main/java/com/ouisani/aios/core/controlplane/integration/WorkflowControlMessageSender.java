package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Canonical lifecycle sender for the one migrated WorkflowEngine
 * POISON_PILL leaf.
 *
 * <p>The old actor signal is represented as a versioned CONTROL envelope and
 * is persisted before it is projected to the legacy mailbox.  The projection
 * claim is also written to the message audit ledger, giving retries an
 * at-most-once boundary across a process restart.  An unresolved claim is
 * reported as IN_DOUBT rather than being replayed.</p>
 */
public final class WorkflowControlMessageSender {

    private static final Set<String> TERMINATION_REASONS = Set.of(
            "NODE_COMPLETED", "NODE_FAILED", "NODE_CANCELLED", "NODE_INTERRUPTED",
            "NODE_TERMINATED");

    private final Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter;
    private final Function<EvidenceRecord, ArtifactEvidenceApplicationService.EvidenceResult>
            evidenceWriter;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;
    private final Function<StableId, List<AgentMessageRepository.AuditRecord>> auditLookup;
    private final BiConsumer<StableId, AgentMessageRepository.ProjectionOutcome> projectionRecorder;
    private final Clock clock;

    public WorkflowControlMessageSender(AgentMessageService messages,
                                        ArtifactEvidenceApplicationService evidence,
                                        CanonicalTeamRegistryMessageGateway legacyGateway,
                                        Clock clock) {
        this(Objects.requireNonNull(messages, "agent message service must not be null")::send,
                Objects.requireNonNull(evidence, "evidence service must not be null")::recordEvidence,
                legacyGateway,
                messages::findAudit,
                (messageId, outcome) -> messages.recordCompatibilityProjection(
                        messageId, outcome, "WORKFLOW_POISON_PILL_" + outcome.name(),
                        "WorkflowControlMessageSender"),
                clock);
    }

    public WorkflowControlMessageSender(AgentMessageService messages,
                                        ArtifactEvidenceApplicationService evidence,
                                        CanonicalTeamRegistryMessageGateway legacyGateway) {
        this(messages, evidence, legacyGateway, Clock.systemUTC());
    }

    /** Injectable seams are package-private and used only by deterministic boundary tests. */
    WorkflowControlMessageSender(
            Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter,
            Function<EvidenceRecord, ArtifactEvidenceApplicationService.EvidenceResult> evidenceWriter,
            CanonicalTeamRegistryMessageGateway legacyGateway,
            Function<StableId, List<AgentMessageRepository.AuditRecord>> auditLookup,
            BiConsumer<StableId, AgentMessageRepository.ProjectionOutcome> projectionRecorder,
            Clock clock) {
        this.canonicalWriter = Objects.requireNonNull(canonicalWriter,
                "canonical control writer must not be null");
        this.evidenceWriter = Objects.requireNonNull(evidenceWriter,
                "control evidence writer must not be null");
        this.legacyGateway = Objects.requireNonNull(legacyGateway,
                "legacy TeamRegistry gateway must not be null");
        this.auditLookup = Objects.requireNonNull(auditLookup,
                "projection audit lookup must not be null");
        this.projectionRecorder = Objects.requireNonNull(projectionRecorder,
                "projection audit writer must not be null");
        this.clock = Objects.requireNonNull(clock, "control message clock must not be null");
    }

    /**
     * Sends one deterministic POISON_PILL control for an accepted task
     * handoff.  The task envelope is the source of identity, Run,
     * correlation, delegation and sequence; callers cannot replace them with
     * a display-name or global-current-run fallback.
     */
    public SendResult sendPoisonPill(AgentMessageEnvelope taskMessage,
                                     String legacyReceiverId,
                                     String terminationReason) {
        String invalid = validate(taskMessage, legacyReceiverId, terminationReason);
        if (invalid != null) return rejected(taskMessage, invalid);

        Instant now = clock.instant();
        if (taskMessage.createdAt().isAfter(now)) {
            return rejected(taskMessage, "WORKFLOW_CONTROL_TIME_INVALID");
        }
        if (taskMessage.sequence() == Long.MAX_VALUE) {
            return rejected(taskMessage, "WORKFLOW_CONTROL_SEQUENCE_OVERFLOW");
        }

        ControlPayload payload = new ControlPayload(ControlPayload.POISON_PILL,
                normalizedReason(terminationReason));
        AgentMessageEnvelope control;
        try {
            control = new AgentMessageEnvelope(
                    SchemaVersion.V1_0,
                    controlMessageId(taskMessage.messageId()),
                    taskMessage.organizationId(), taskMessage.runId(), taskMessage.planVersionId(),
                    taskMessage.fromAgentInstanceId(), null,
                    taskMessage.toAgentInstanceId(), AgentMessageType.CONTROL,
                    taskMessage.messageId(), taskMessage.correlationId(),
                    taskMessage.sequence() + 1, taskMessage.createdAt(),
                    payload.payloadType(), payload, List.of(), List.of(),
                    taskMessage.delegationId());
        } catch (RuntimeException invalidEnvelope) {
            return rejected(taskMessage, "WORKFLOW_CONTROL_CONTEXT_INVALID");
        }

        AgentMessageService.SendResult persisted;
        try {
            persisted = canonicalWriter.apply(control);
        } catch (RuntimeException failure) {
            return rejected(control, "WORKFLOW_CANONICAL_CONTROL_SEND_FAILED");
        }
        if (persisted == null || persisted.messageId() == null
                || !control.messageId().equals(persisted.messageId())) {
            return rejected(control, "WORKFLOW_CANONICAL_CONTROL_RESULT_INVALID");
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return rejected(control, safeReason(persisted.reasonCode(),
                    "WORKFLOW_CANONICAL_CONTROL_REJECTED"));
        }

        StableId evidenceId = evidenceId(control.messageId());
        ArtifactEvidenceApplicationService.EvidenceResult evidence = recordEvidence(
                control, evidenceId, payload.reason());
        if (evidence == null || (evidence.outcome() != ArtifactEvidenceApplicationService.Outcome.CREATED
                && evidence.outcome() != ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT)) {
            return new SendResult(Outcome.EVIDENCE_GAP, control.messageId(), evidenceId,
                    evidence == null || evidence.error() == null
                            ? "WORKFLOW_TERMINATION_EVIDENCE_WRITE_FAILED"
                            : safeReason(evidence.error().code(), "WORKFLOW_TERMINATION_EVIDENCE_GAP"));
        }

        ProjectionState previous = projectionState(control.messageId());
        if (previous == ProjectionState.ACCEPTED) {
            return new SendResult(Outcome.DUPLICATE, control.messageId(), evidenceId,
                    "WORKFLOW_POISON_PILL_IDEMPOTENT");
        }
        if (previous == ProjectionState.CLAIMED || previous == ProjectionState.FAILED) {
            return new SendResult(Outcome.DELIVERY_FAILED, control.messageId(), evidenceId,
                    "WORKFLOW_POISON_PILL_IN_DOUBT");
        }

        if (!recordProjection(control.messageId(), AgentMessageRepository.ProjectionOutcome.CLAIMED)) {
            return new SendResult(Outcome.DELIVERY_FAILED, control.messageId(), evidenceId,
                    "WORKFLOW_POISON_PILL_CLAIM_FAILED");
        }

        CanonicalTeamRegistryMessageGateway.DeliveryResult projected;
        try {
            projected = legacyGateway.deliverAcceptedPoisonPill(control, persisted,
                    legacyReceiverId);
        } catch (RuntimeException failure) {
            recordProjection(control.messageId(), AgentMessageRepository.ProjectionOutcome.FAILED);
            return new SendResult(Outcome.DELIVERY_FAILED, control.messageId(), evidenceId,
                    "WORKFLOW_POISON_PILL_PROJECTION_FAILED");
        }
        if (projected == null
                || projected.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
            recordProjection(control.messageId(), AgentMessageRepository.ProjectionOutcome.FAILED);
            return new SendResult(Outcome.DELIVERY_FAILED, control.messageId(), evidenceId,
                    projected == null ? "WORKFLOW_POISON_PILL_PROJECTION_FAILED"
                            : safeReason(projected.reasonCode(), "WORKFLOW_POISON_PILL_PROJECTION_GAP"));
        }
        if (!recordProjection(control.messageId(), AgentMessageRepository.ProjectionOutcome.ACCEPTED)) {
            return new SendResult(Outcome.DELIVERY_FAILED, control.messageId(), evidenceId,
                    "WORKFLOW_POISON_PILL_LEDGER_WRITE_FAILED");
        }
        return new SendResult(Outcome.SENT, control.messageId(), evidenceId,
                "WORKFLOW_POISON_PILL_PUBLISHED");
    }

    private ArtifactEvidenceApplicationService.EvidenceResult recordEvidence(
            AgentMessageEnvelope message, StableId evidenceId, String reason) {
        EvidenceRecord value = new EvidenceRecord(
                evidenceId, message.organizationId(), message.runId(),
                null, null, message.delegationId(), null, null, null,
                message.messageId(), null, "WORKFLOW_AGENT_TERMINATION",
                "canonical WorkflowEngine termination control: " + reason,
                message.createdAt());
        try {
            return evidenceWriter.apply(value);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private ProjectionState projectionState(StableId messageId) {
        List<AgentMessageRepository.AuditRecord> records;
        try {
            records = auditLookup.apply(messageId);
        } catch (RuntimeException failure) {
            return ProjectionState.FAILED;
        }
        boolean accepted = records.stream().anyMatch(record ->
                "WORKFLOW_POISON_PILL_ACCEPTED".equals(record.reasonCode()));
        if (accepted) return ProjectionState.ACCEPTED;
        boolean claimed = records.stream().anyMatch(record ->
                "WORKFLOW_POISON_PILL_CLAIMED".equals(record.reasonCode()));
        if (claimed) return ProjectionState.CLAIMED;
        boolean failed = records.stream().anyMatch(record ->
                "WORKFLOW_POISON_PILL_FAILED".equals(record.reasonCode()));
        return failed ? ProjectionState.FAILED : ProjectionState.NONE;
    }

    private boolean recordProjection(StableId messageId,
                                     AgentMessageRepository.ProjectionOutcome outcome) {
        try {
            projectionRecorder.accept(messageId, outcome);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static String validate(AgentMessageEnvelope taskMessage,
                                   String legacyReceiverId,
                                   String terminationReason) {
        if (taskMessage == null) return "WORKFLOW_CANONICAL_CONTROL_CONTEXT_REQUIRED";
        if (taskMessage.messageType() != AgentMessageType.TASK_HANDOFF
                || taskMessage.toAgentInstanceId() == null
                || taskMessage.delegationId() == null) {
            return "WORKFLOW_CONTROL_CONTEXT_INVALID";
        }
        if (legacyReceiverId == null || legacyReceiverId.isBlank()
                || !legacyReceiverId.equals(legacyReceiverId.trim())) {
            return "WORKFLOW_LEGACY_TARGET_REQUIRED";
        }
        if (!legacyReceiverId.equals(taskMessage.toAgentInstanceId().value())) {
            return "LEGACY_TARGET_IDENTITY_MISMATCH";
        }
        return normalizeReasonOrNull(terminationReason) == null
                ? "WORKFLOW_TERMINATION_REASON_INVALID" : null;
    }

    private static String normalizedReason(String value) {
        String normalized = normalizeReasonOrNull(value);
        return normalized == null ? "NODE_TERMINATED" : normalized;
    }

    private static String normalizeReasonOrNull(String value) {
        if (value == null) return null;
        String normalized = value.trim();
        return TERMINATION_REASONS.contains(normalized) ? normalized : null;
    }

    private static StableId controlMessageId(StableId taskMessageId) {
        String source = "workflow-poison-control|" + taskMessageId.value();
        return new StableId("workflow-poison-" + UUID.nameUUIDFromBytes(
                source.getBytes(StandardCharsets.UTF_8)));
    }

    private static StableId evidenceId(StableId messageId) {
        String source = "workflow-poison-evidence|" + messageId.value();
        return new StableId("workflow-poison-evidence-" + UUID.nameUUIDFromBytes(
                source.getBytes(StandardCharsets.UTF_8)));
    }

    private static SendResult rejected(AgentMessageEnvelope message, String reason) {
        StableId messageId = message == null ? null : message.messageId();
        StableId evidenceId = messageId == null ? null : evidenceId(controlMessageId(messageId));
        return new SendResult(Outcome.REJECTED, messageId, evidenceId,
                safeReason(reason, "WORKFLOW_CONTROL_REJECTED"));
    }

    private static String safeReason(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String normalized = value.trim();
        return normalized.matches("[A-Z0-9_:-]{1,128}") ? normalized : fallback;
    }

    private enum ProjectionState { NONE, CLAIMED, ACCEPTED, FAILED }

    public enum Outcome { SENT, DUPLICATE, REJECTED, EVIDENCE_GAP, DELIVERY_FAILED }

    public record SendResult(Outcome outcome, StableId controlMessageId,
                             StableId evidenceId, String reasonCode) {
        public SendResult {
            outcome = Objects.requireNonNull(outcome, "control send outcome must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "control send reason must not be null");
        }

        public boolean accepted() {
            return outcome == Outcome.SENT || outcome == Outcome.DUPLICATE;
        }
    }
}
