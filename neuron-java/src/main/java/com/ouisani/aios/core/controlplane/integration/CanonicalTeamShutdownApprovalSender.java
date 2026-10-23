package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamShutdownApprovalMessageSender;
import com.ouisani.aios.core.team.TeamTerminationMessageSender;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Canonical boundary for the exact legacy {@code TeamManager#approveShutdown}
 * leaf.
 *
 * <p>A shutdown approval is a control-plane message decision, not an Action
 * approval and cannot create a permanent bypass.  The original QUESTION must
 * already exist in the canonical message store.  The lead's structured
 * ALLOW_ONCE answer is then persisted, evidenced, and projected at most once
 * before the existing canonical termination sender is invoked.  A projection
 * or termination uncertainty never removes the in-memory team and is never
 * repaired by replaying a legacy mailbox signal.</p>
 */
public final class CanonicalTeamShutdownApprovalSender
        implements TeamShutdownApprovalMessageSender {

    private static final String SOURCE = "TeamManager.approveShutdown";
    private static final String EVIDENCE_KIND = "TEAM_SHUTDOWN_APPROVAL";
    private static final String ALLOW_ONCE = "ALLOW_ONCE";

    private final AgentMessageService messages;
    private final Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter;
    private final ArtifactEvidenceApplicationService evidence;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;
    private final TeamTerminationMessageSender termination;
    private final Clock clock;

    public CanonicalTeamShutdownApprovalSender(
            AgentMessageService messages,
            ArtifactEvidenceApplicationService evidence,
            CanonicalTeamRegistryMessageGateway legacyGateway,
            TeamTerminationMessageSender termination,
            Clock clock) {
        this.messages = Objects.requireNonNull(messages,
                "agent message service must not be null");
        this.canonicalWriter = this.messages::send;
        this.evidence = Objects.requireNonNull(evidence,
                "artifact evidence service must not be null");
        this.legacyGateway = Objects.requireNonNull(legacyGateway,
                "legacy team gateway must not be null");
        this.termination = Objects.requireNonNull(termination,
                "canonical termination sender must not be null");
        this.clock = Objects.requireNonNull(clock, "shutdown approval clock must not be null");
    }

    public CanonicalTeamShutdownApprovalSender(
            AgentMessageService messages,
            ArtifactEvidenceApplicationService evidence,
            CanonicalTeamRegistryMessageGateway legacyGateway,
            TeamTerminationMessageSender termination) {
        this(messages, evidence, legacyGateway, termination, Clock.systemUTC());
    }

    @Override
    public DeliveryResult approve(TeamManager.TeamState team,
                                  String leadId,
                                  StableId requestMessageId,
                                  AgentMessageEnvelope approvalMessage) {
        String invalid = validate(team, leadId, requestMessageId, approvalMessage);
        if (invalid != null) return DeliveryResult.rejected(invalid);

        AgentMessageRepository.StoredMessage request = messages.find(requestMessageId)
                .orElse(null);
        if (request == null || !canonicalDeliveryAccepted(request.deliveryStatus())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REQUEST_NOT_PERSISTED");
        }
        AgentMessageEnvelope requestMessage = request.message();
        String requestInvalid = validateRequest(team, leadId, requestMessage);
        if (requestInvalid != null) return DeliveryResult.rejected(requestInvalid);
        if (!requestMessage.organizationId().equals(approvalMessage.organizationId())
                || !requestMessage.runId().equals(approvalMessage.runId())
                || !requestMessage.planVersionId().equals(approvalMessage.planVersionId())
                || !requestMessage.correlationId().equals(approvalMessage.correlationId())
                || !requestMessage.fromAgentInstanceId().equals(approvalMessage.toAgentInstanceId())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_SCOPE_INVALID");
        }

        String existing = conflictingApproval(requestMessageId, approvalMessage);
        if (existing != null) return DeliveryResult.rejected(existing);

        AgentMessageService.SendResult persisted;
        try {
            persisted = canonicalWriter.apply(approvalMessage);
        } catch (RuntimeException failure) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_CANONICAL_WRITE_FAILED");
        }
        if (persisted == null || persisted.messageId() == null
                || !approvalMessage.messageId().equals(persisted.messageId())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_CANONICAL_RESULT_INVALID");
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return DeliveryResult.rejected(safeReason(persisted.reasonCode(),
                    "TEAM_SHUTDOWN_APPROVAL_CANONICAL_REJECTED"));
        }
        AgentMessageRepository.StoredMessage storedApproval = messages.find(
                approvalMessage.messageId()).orElse(null);
        if (storedApproval == null || !canonicalDeliveryAccepted(storedApproval.deliveryStatus())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_DELIVERY_UNCERTAIN");
        }

        ArtifactEvidenceApplicationService.EvidenceResult evidenceResult;
        try {
            evidenceResult = evidence.recordEvidence(new EvidenceRecord(
                    evidenceId(approvalMessage.messageId()), approvalMessage.organizationId(),
                    approvalMessage.runId(), null, null, approvalMessage.delegationId(),
                    null, null, null, approvalMessage.messageId(), null, EVIDENCE_KIND,
                    "canonical TeamManager shutdown approval", approvalMessage.createdAt()));
        } catch (RuntimeException failure) {
            evidenceResult = null;
        }
        if (evidenceResult == null
                || (evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.CREATED
                && evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT)) {
            return DeliveryResult.rejected(evidenceResult == null || evidenceResult.error() == null
                    ? "TEAM_SHUTDOWN_APPROVAL_EVIDENCE_GAP"
                    : safeReason(evidenceResult.error().code(),
                    "TEAM_SHUTDOWN_APPROVAL_EVIDENCE_GAP"));
        }

        ProjectionState previous = projectionState(approvalMessage.messageId());
        if (previous == ProjectionState.CLAIMED || previous == ProjectionState.FAILED) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_PROJECTION_IN_DOUBT");
        }
        if (previous == ProjectionState.NONE
                && !recordProjection(approvalMessage.messageId(),
                AgentMessageRepository.ProjectionOutcome.CLAIMED)) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_PROJECTION_CLAIM_FAILED");
        }

        if (previous == ProjectionState.NONE) {
            AgentMessageService.SendResult projectionResult = persisted.outcome()
                    == AgentMessageService.Outcome.DUPLICATE
                    ? new AgentMessageService.SendResult(AgentMessageService.Outcome.SENT,
                    persisted.messageId(), "MESSAGE_IDEMPOTENT") : persisted;
            CanonicalTeamRegistryMessageGateway.DeliveryResult projected;
            try {
                projected = legacyGateway.deliverAccepted(approvalMessage, projectionResult);
            } catch (RuntimeException failure) {
                recordProjection(approvalMessage.messageId(),
                        AgentMessageRepository.ProjectionOutcome.FAILED);
                return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_PROJECTION_FAILED");
            }
            if (projected == null
                    || projected.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
                recordProjection(approvalMessage.messageId(),
                        AgentMessageRepository.ProjectionOutcome.FAILED);
                return DeliveryResult.rejected(projected == null
                        ? "TEAM_SHUTDOWN_APPROVAL_PROJECTION_FAILED"
                        : safeReason(projected.reasonCode(),
                        "TEAM_SHUTDOWN_APPROVAL_PROJECTION_GAP"));
            }
            if (!recordProjection(approvalMessage.messageId(),
                    AgentMessageRepository.ProjectionOutcome.ACCEPTED)) {
                return DeliveryResult.rejected("TEAM_SHUTDOWN_APPROVAL_PROJECTION_LEDGER_WRITE_FAILED");
            }
        }

        TeamTerminationMessageSender.DeliveryResult terminated;
        try {
            terminated = termination.deliver(team, leadId, terminationContext(team, approvalMessage));
        } catch (RuntimeException failure) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_TERMINATION_IN_DOUBT");
        }
        if (terminated == null || !terminated.accepted()) {
            return DeliveryResult.rejected(terminated == null
                    ? "TEAM_SHUTDOWN_TERMINATION_IN_DOUBT"
                    : safeReason(terminated.reasonCode(), "TEAM_SHUTDOWN_TERMINATION_IN_DOUBT"));
        }
        return previous == ProjectionState.ACCEPTED
                ? DeliveryResult.idempotent() : DeliveryResult.acceptedResult();
    }

    private String validate(TeamManager.TeamState team,
                            String leadId,
                            StableId requestMessageId,
                            AgentMessageEnvelope approval) {
        if (team == null || leadId == null || leadId.isBlank() || requestMessageId == null
                || approval == null) return "TEAM_SHUTDOWN_APPROVAL_CONTEXT_REQUIRED";
        if (!team.leadAgentId().equals(leadId)) return "TEAM_SHUTDOWN_APPROVER_NOT_LEAD";
        if (approval.messageType() != AgentMessageType.ANSWER
                || !(approval.payload() instanceof AnswerPayload answer)
                || !ALLOW_ONCE.equals(answer.answer())) {
            return "TEAM_SHUTDOWN_APPROVAL_ALLOW_ONCE_REQUIRED";
        }
        if (approval.fromAgentInstanceId() == null
                || !leadId.equals(approval.fromAgentInstanceId().value())) {
            return "TEAM_SHUTDOWN_APPROVER_SOURCE_INVALID";
        }
        if (approval.toAgentInstanceId() == null
                || !team.members().containsKey(approval.toAgentInstanceId().value())
                || leadId.equals(approval.toAgentInstanceId().value())) {
            return "TEAM_SHUTDOWN_APPROVAL_TARGET_INVALID";
        }
        if (!requestMessageId.equals(approval.causationId())) {
            return "TEAM_SHUTDOWN_APPROVAL_CAUSATION_INVALID";
        }
        if (approval.delegationId() == null) return "TEAM_SHUTDOWN_APPROVAL_DELEGATION_REQUIRED";
        if (approval.createdAt().isAfter(clock.instant())) return "TEAM_SHUTDOWN_APPROVAL_IN_FUTURE";
        return null;
    }

    private static String validateRequest(TeamManager.TeamState team,
                                           String leadId,
                                           AgentMessageEnvelope request) {
        if (request == null || request.messageType() != AgentMessageType.QUESTION
                || !(request.payload() instanceof QuestionPayload)
                || request.fromAgentInstanceId() == null
                || request.toAgentInstanceId() == null
                || !leadId.equals(request.toAgentInstanceId().value())
                || request.delegationId() == null
                || !team.members().containsKey(request.fromAgentInstanceId().value())
                || leadId.equals(request.fromAgentInstanceId().value())) {
            return "TEAM_SHUTDOWN_REQUEST_BINDING_INVALID";
        }
        return null;
    }

    private String conflictingApproval(StableId requestMessageId,
                                       AgentMessageEnvelope candidate) {
        try {
            for (AgentMessageRepository.StoredMessage value : messages.findByRun(
                    candidate.organizationId(), candidate.runId())) {
                AgentMessageEnvelope message = value.message();
                if (message.messageType() == AgentMessageType.ANSWER
                        && requestMessageId.equals(message.causationId())
                        && !candidate.messageId().equals(message.messageId())) {
                    return "TEAM_SHUTDOWN_APPROVAL_CONFLICT";
                }
            }
        } catch (RuntimeException failure) {
            return "TEAM_SHUTDOWN_APPROVAL_LOOKUP_FAILED";
        }
        return null;
    }

    private TeamTerminationMessageSender.CanonicalTerminationContext terminationContext(
            TeamManager.TeamState team, AgentMessageEnvelope approval) {
        List<String> targets = new ArrayList<>(team.members().keySet());
        targets.sort(Comparator.naturalOrder());
        LinkedHashMap<String, AgentMessageEnvelope> result = new LinkedHashMap<>();
        long sequence = approval.sequence();
        for (String target : targets) {
            if (sequence == Long.MAX_VALUE) {
                throw new IllegalStateException("TEAM_SHUTDOWN_SEQUENCE_EXHAUSTED");
            }
            sequence++;
            ControlPayload payload = new ControlPayload(ControlPayload.POISON_PILL,
                    "approved shutdown");
            result.put(target, new AgentMessageEnvelope(
                    SchemaVersion.V1_0,
                    derivedMessageId(approval.messageId(), target),
                    approval.organizationId(), approval.runId(), approval.planVersionId(),
                    approval.fromAgentInstanceId(), null, new StableId(target),
                    AgentMessageType.CONTROL, approval.messageId(), approval.correlationId(),
                    sequence, approval.createdAt(), payload.payloadType(), payload,
                    List.of(), List.of(), approval.delegationId()));
        }
        return new TeamTerminationMessageSender.CanonicalTerminationContext(result);
    }

    private ProjectionState projectionState(StableId messageId) {
        List<AgentMessageRepository.AuditRecord> records;
        try {
            records = messages.findAudit(messageId);
        } catch (RuntimeException failure) {
            return ProjectionState.FAILED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_SHUTDOWN_APPROVAL_ACCEPTED".equals(record.reasonCode()))) {
            return ProjectionState.ACCEPTED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_SHUTDOWN_APPROVAL_CLAIMED".equals(record.reasonCode()))) {
            return ProjectionState.CLAIMED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_SHUTDOWN_APPROVAL_FAILED".equals(record.reasonCode()))) {
            return ProjectionState.FAILED;
        }
        return ProjectionState.NONE;
    }

    private boolean recordProjection(StableId messageId,
                                     AgentMessageRepository.ProjectionOutcome outcome) {
        try {
            messages.recordCompatibilityProjection(messageId, outcome,
                    switch (outcome) {
                        case CLAIMED -> "TEAM_SHUTDOWN_APPROVAL_CLAIMED";
                        case ACCEPTED -> "TEAM_SHUTDOWN_APPROVAL_ACCEPTED";
                        case FAILED -> "TEAM_SHUTDOWN_APPROVAL_FAILED";
                    }, SOURCE);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static boolean canonicalDeliveryAccepted(AgentMessageRepository.DeliveryStatus status) {
        return status == AgentMessageRepository.DeliveryStatus.PUBLISHED
                || status == AgentMessageRepository.DeliveryStatus.DUPLICATE;
    }

    private static StableId evidenceId(StableId messageId) {
        return new StableId("team-shutdown-approval-evidence-" + digest(messageId.value()));
    }

    private static StableId derivedMessageId(StableId approvalId, String target) {
        return new StableId("team-shutdown-poison-" + digest(approvalId.value() + "|" + target));
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(32);
            for (int i = 0; i < 16; i++) result.append(String.format("%02x", bytes[i]));
            return result.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("TEAM_SHUTDOWN_MESSAGE_ID_DERIVATION_UNAVAILABLE");
        }
    }

    private static String safeReason(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String normalized = value.trim();
        return normalized.matches("[A-Z0-9_:-]{1,128}") ? normalized : fallback;
    }

    private enum ProjectionState { NONE, CLAIMED, ACCEPTED, FAILED }
}
