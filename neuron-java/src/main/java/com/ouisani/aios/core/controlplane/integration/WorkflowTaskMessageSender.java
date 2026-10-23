package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Function;
import java.util.UUID;

/**
 * Canonical sender for the one migrated WorkflowEngine task-assignment leaf.
 *
 * <p>The legacy mailbox is reached only after AgentMessageService accepts the
 * envelope and the Evidence service can persist a reverse-linkable record.
 * This class deliberately has no overload accepting MailMessage or a free
 * text sender identity.</p>
 */
public final class WorkflowTaskMessageSender {

    private final Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter;
    private final Function<EvidenceRecord, ArtifactEvidenceApplicationService.EvidenceResult>
            evidenceWriter;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;

    public WorkflowTaskMessageSender(AgentMessageService messages,
                                     ArtifactEvidenceApplicationService evidence,
                                     CanonicalTeamRegistryMessageGateway legacyGateway) {
        this(Objects.requireNonNull(messages, "agent message service must not be null")::send,
                Objects.requireNonNull(evidence, "evidence service must not be null")::recordEvidence,
                legacyGateway);
    }

    /** Injectable seams are limited to deterministic boundary tests. */
    WorkflowTaskMessageSender(
            Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter,
            Function<EvidenceRecord, ArtifactEvidenceApplicationService.EvidenceResult> evidenceWriter,
            CanonicalTeamRegistryMessageGateway legacyGateway) {
        this.canonicalWriter = Objects.requireNonNull(canonicalWriter,
                "canonical message writer must not be null");
        this.evidenceWriter = Objects.requireNonNull(evidenceWriter,
                "evidence writer must not be null");
        this.legacyGateway = Objects.requireNonNull(legacyGateway,
                "legacy TeamRegistry gateway must not be null");
    }

    /** Sends one already-built canonical TASK_HANDOFF and projects it once. */
    public SendResult send(AgentMessageEnvelope message,
                           String legacyReceiverId,
                           Object legacyTaskPayload) {
        String invalid = validate(message, legacyReceiverId, legacyTaskPayload);
        if (invalid != null) return rejected(message, invalid);

        AgentMessageService.SendResult persisted;
        try {
            persisted = canonicalWriter.apply(message);
        } catch (RuntimeException failure) {
            return rejected(message, "WORKFLOW_CANONICAL_SEND_FAILED");
        }
        if (persisted == null || persisted.messageId() == null
                || !message.messageId().equals(persisted.messageId())) {
            return rejected(message, "WORKFLOW_CANONICAL_RESULT_INVALID");
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return rejected(message, safeReason(persisted.reasonCode(),
                    "WORKFLOW_CANONICAL_SEND_REJECTED"));
        }

        StableId evidenceId = evidenceId(message.messageId());
        ArtifactEvidenceApplicationService.EvidenceResult evidence = recordEvidence(
                message, evidenceId);
        if (evidence == null || (evidence.outcome() != ArtifactEvidenceApplicationService.Outcome.CREATED
                && evidence.outcome() != ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT)) {
            return new SendResult(Outcome.EVIDENCE_GAP, message.messageId(), evidenceId,
                    evidence == null || evidence.error() == null
                            ? "WORKFLOW_EVIDENCE_WRITE_FAILED" : safeReason(
                            evidence.error().code(), "WORKFLOW_EVIDENCE_GAP"));
        }

        // A duplicate means the canonical message already crossed this leaf;
        // never project the legacy side effect a second time.
        if (persisted.outcome() == AgentMessageService.Outcome.DUPLICATE) {
            return new SendResult(Outcome.DUPLICATE, message.messageId(), evidenceId,
                    "WORKFLOW_TASK_IDEMPOTENT");
        }

        CanonicalTeamRegistryMessageGateway.DeliveryResult projected;
        try {
            projected = legacyGateway.deliverAcceptedTask(message, persisted,
                    legacyReceiverId, legacyTaskPayload);
        } catch (RuntimeException failure) {
            return new SendResult(Outcome.DELIVERY_FAILED, message.messageId(), evidenceId,
                    "WORKFLOW_LEGACY_PROJECTION_FAILED");
        }
        if (projected == null
                || projected.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
            return new SendResult(Outcome.DELIVERY_FAILED, message.messageId(), evidenceId,
                    projected == null ? "WORKFLOW_LEGACY_PROJECTION_FAILED"
                            : safeReason(projected.reasonCode(), "WORKFLOW_LEGACY_PROJECTION_GAP"));
        }
        return new SendResult(Outcome.SENT, message.messageId(), evidenceId,
                "WORKFLOW_TASK_PUBLISHED");
    }

    private ArtifactEvidenceApplicationService.EvidenceResult recordEvidence(
            AgentMessageEnvelope message, StableId evidenceId) {
        EvidenceRecord value = new EvidenceRecord(
                evidenceId, message.organizationId(), message.runId(),
                null, null, message.delegationId(), null, null, null,
                message.messageId(), null, "WORKFLOW_TASK_DISPATCH",
                "canonical WorkflowEngine task dispatch", message.createdAt());
        try {
            return evidenceWriter.apply(value);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static String validate(AgentMessageEnvelope message,
                                   String legacyReceiverId,
                                   Object legacyTaskPayload) {
        if (message == null) return "WORKFLOW_CANONICAL_CONTEXT_REQUIRED";
        if (message.messageType() != AgentMessageType.TASK_HANDOFF
                || message.toAgentInstanceId() == null
                || message.delegationId() == null) {
            return "WORKFLOW_TASK_HANDOFF_CONTEXT_INVALID";
        }
        if (legacyReceiverId == null || legacyReceiverId.isBlank()
                || !legacyReceiverId.equals(legacyReceiverId.trim())) {
            return "WORKFLOW_LEGACY_TARGET_REQUIRED";
        }
        if (legacyTaskPayload == null) return "WORKFLOW_TASK_PAYLOAD_REQUIRED";
        return null;
    }

    private static StableId evidenceId(StableId messageId) {
        String hash = UUID.nameUUIDFromBytes(
                ("workflow-task-evidence|" + messageId.value()).getBytes(StandardCharsets.UTF_8))
                .toString();
        return new StableId("workflow-task-evidence-" + hash);
    }

    private static SendResult rejected(AgentMessageEnvelope message, String reason) {
        return new SendResult(Outcome.REJECTED, message == null ? null : message.messageId(),
                message == null ? null : evidenceId(message.messageId()), safeReason(reason,
                "WORKFLOW_TASK_REJECTED"));
    }

    private static String safeReason(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String normalized = value.trim();
        return normalized.matches("[A-Z0-9_:-]{1,128}") ? normalized : fallback;
    }

    public enum Outcome { SENT, DUPLICATE, REJECTED, EVIDENCE_GAP, DELIVERY_FAILED }

    public record SendResult(Outcome outcome, StableId messageId,
                             StableId evidenceId, String reasonCode) {
        public SendResult {
            outcome = Objects.requireNonNull(outcome, "workflow send outcome must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "workflow send reason must not be null");
        }

        public boolean accepted() {
            return outcome == Outcome.SENT || outcome == Outcome.DUPLICATE;
        }
    }
}
