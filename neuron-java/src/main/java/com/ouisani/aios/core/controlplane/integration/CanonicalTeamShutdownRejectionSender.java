package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamShutdownRejectionMessageSender;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Canonical boundary for the exact legacy {@code TeamManager#rejectShutdown}
 * leaf.  Rejection is a durable ANSWER/DENY message; it is never inferred
 * from a team name or projected before the request and Evidence are verified.
 */
public final class CanonicalTeamShutdownRejectionSender
        implements TeamShutdownRejectionMessageSender {

    private static final String SOURCE = "TeamManager.rejectShutdown";
    private static final String EVIDENCE_KIND = "TEAM_SHUTDOWN_REJECTION";
    private static final String DENY = "DENY";

    private final AgentMessageService messages;
    private final Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter;
    private final ArtifactEvidenceApplicationService evidence;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;
    private final Clock clock;

    public CanonicalTeamShutdownRejectionSender(
            AgentMessageService messages,
            ArtifactEvidenceApplicationService evidence,
            CanonicalTeamRegistryMessageGateway legacyGateway,
            Clock clock) {
        this.messages = Objects.requireNonNull(messages,
                "agent message service must not be null");
        this.canonicalWriter = this.messages::send;
        this.evidence = Objects.requireNonNull(evidence,
                "artifact evidence service must not be null");
        this.legacyGateway = Objects.requireNonNull(legacyGateway,
                "legacy team gateway must not be null");
        this.clock = Objects.requireNonNull(clock, "shutdown rejection clock must not be null");
    }

    public CanonicalTeamShutdownRejectionSender(
            AgentMessageService messages,
            ArtifactEvidenceApplicationService evidence,
            CanonicalTeamRegistryMessageGateway legacyGateway) {
        this(messages, evidence, legacyGateway, Clock.systemUTC());
    }

    @Override
    public DeliveryResult reject(TeamManager.TeamState team,
                                 String leadId,
                                 StableId requestMessageId,
                                 AgentMessageEnvelope rejectionMessage) {
        String invalid = validate(team, leadId, requestMessageId, rejectionMessage);
        if (invalid != null) return DeliveryResult.rejected(invalid);

        AgentMessageRepository.StoredMessage storedRequest = messages.find(requestMessageId)
                .orElse(null);
        if (storedRequest == null || !canonicalDeliveryAccepted(storedRequest.deliveryStatus())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REQUEST_NOT_PERSISTED");
        }
        AgentMessageEnvelope request = storedRequest.message();
        String requestInvalid = validateRequest(team, leadId, request);
        if (requestInvalid != null) return DeliveryResult.rejected(requestInvalid);
        if (!request.organizationId().equals(rejectionMessage.organizationId())
                || !request.runId().equals(rejectionMessage.runId())
                || !request.planVersionId().equals(rejectionMessage.planVersionId())
                || !request.correlationId().equals(rejectionMessage.correlationId())
                || !request.fromAgentInstanceId().equals(rejectionMessage.toAgentInstanceId())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_SCOPE_INVALID");
        }
        String existing = conflictingDecision(requestMessageId, rejectionMessage);
        if (existing != null) return DeliveryResult.rejected(existing);

        AgentMessageService.SendResult persisted;
        try {
            persisted = canonicalWriter.apply(rejectionMessage);
        } catch (RuntimeException failure) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_CANONICAL_WRITE_FAILED");
        }
        if (persisted == null || persisted.messageId() == null
                || !rejectionMessage.messageId().equals(persisted.messageId())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_CANONICAL_RESULT_INVALID");
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return DeliveryResult.rejected(safeReason(persisted.reasonCode(),
                    "TEAM_SHUTDOWN_REJECTION_CANONICAL_REJECTED"));
        }
        AgentMessageRepository.StoredMessage storedRejection = messages.find(
                rejectionMessage.messageId()).orElse(null);
        if (storedRejection == null || !canonicalDeliveryAccepted(storedRejection.deliveryStatus())) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_DELIVERY_UNCERTAIN");
        }

        ArtifactEvidenceApplicationService.EvidenceResult evidenceResult;
        try {
            evidenceResult = evidence.recordEvidence(new EvidenceRecord(
                    evidenceId(rejectionMessage.messageId()), rejectionMessage.organizationId(),
                    rejectionMessage.runId(), null, null, rejectionMessage.delegationId(),
                    null, null, null, rejectionMessage.messageId(), null, EVIDENCE_KIND,
                    "canonical TeamManager shutdown rejection", rejectionMessage.createdAt()));
        } catch (RuntimeException failure) {
            evidenceResult = null;
        }
        if (evidenceResult == null
                || (evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.CREATED
                && evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT)) {
            return DeliveryResult.rejected(evidenceResult == null || evidenceResult.error() == null
                    ? "TEAM_SHUTDOWN_REJECTION_EVIDENCE_GAP"
                    : safeReason(evidenceResult.error().code(),
                    "TEAM_SHUTDOWN_REJECTION_EVIDENCE_GAP"));
        }

        ProjectionState previous = projectionState(rejectionMessage.messageId());
        if (previous == ProjectionState.CLAIMED || previous == ProjectionState.FAILED) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_PROJECTION_IN_DOUBT");
        }
        if (previous == ProjectionState.NONE
                && !recordProjection(rejectionMessage.messageId(),
                AgentMessageRepository.ProjectionOutcome.CLAIMED)) {
            return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_PROJECTION_CLAIM_FAILED");
        }
        if (previous == ProjectionState.NONE) {
            AgentMessageService.SendResult projectionResult = persisted.outcome()
                    == AgentMessageService.Outcome.DUPLICATE
                    ? new AgentMessageService.SendResult(AgentMessageService.Outcome.SENT,
                    persisted.messageId(), "MESSAGE_IDEMPOTENT") : persisted;
            CanonicalTeamRegistryMessageGateway.DeliveryResult projected;
            try {
                projected = legacyGateway.deliverAccepted(rejectionMessage, projectionResult);
            } catch (RuntimeException failure) {
                recordProjection(rejectionMessage.messageId(),
                        AgentMessageRepository.ProjectionOutcome.FAILED);
                return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_PROJECTION_FAILED");
            }
            if (projected == null
                    || projected.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
                recordProjection(rejectionMessage.messageId(),
                        AgentMessageRepository.ProjectionOutcome.FAILED);
                return DeliveryResult.rejected(projected == null
                        ? "TEAM_SHUTDOWN_REJECTION_PROJECTION_FAILED"
                        : safeReason(projected.reasonCode(),
                        "TEAM_SHUTDOWN_REJECTION_PROJECTION_GAP"));
            }
            if (!recordProjection(rejectionMessage.messageId(),
                    AgentMessageRepository.ProjectionOutcome.ACCEPTED)) {
                return DeliveryResult.rejected("TEAM_SHUTDOWN_REJECTION_PROJECTION_LEDGER_WRITE_FAILED");
            }
        }
        return previous == ProjectionState.ACCEPTED
                ? DeliveryResult.idempotent() : DeliveryResult.acceptedResult();
    }

    private String validate(TeamManager.TeamState team,
                            String leadId,
                            StableId requestMessageId,
                            AgentMessageEnvelope rejection) {
        if (team == null || leadId == null || leadId.isBlank() || requestMessageId == null
                || rejection == null) return "TEAM_SHUTDOWN_REJECTION_CONTEXT_REQUIRED";
        if (!team.leadAgentId().equals(leadId)) return "TEAM_SHUTDOWN_REJECTOR_NOT_LEAD";
        if (rejection.messageType() != AgentMessageType.ANSWER
                || !(rejection.payload() instanceof AnswerPayload answer)
                || !DENY.equals(answer.answer())) {
            return "TEAM_SHUTDOWN_REJECTION_DENY_REQUIRED";
        }
        if (rejection.fromAgentInstanceId() == null
                || !leadId.equals(rejection.fromAgentInstanceId().value())) {
            return "TEAM_SHUTDOWN_REJECTOR_SOURCE_INVALID";
        }
        if (rejection.toAgentInstanceId() == null
                || !team.members().containsKey(rejection.toAgentInstanceId().value())
                || leadId.equals(rejection.toAgentInstanceId().value())) {
            return "TEAM_SHUTDOWN_REJECTION_TARGET_INVALID";
        }
        if (!requestMessageId.equals(rejection.causationId())) {
            return "TEAM_SHUTDOWN_REJECTION_CAUSATION_INVALID";
        }
        if (rejection.delegationId() == null) return "TEAM_SHUTDOWN_REJECTION_DELEGATION_REQUIRED";
        if (rejection.createdAt().isAfter(clock.instant())) return "TEAM_SHUTDOWN_REJECTION_IN_FUTURE";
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

    private String conflictingDecision(StableId requestMessageId,
                                       AgentMessageEnvelope candidate) {
        try {
            for (AgentMessageRepository.StoredMessage value : messages.findByRun(
                    candidate.organizationId(), candidate.runId())) {
                AgentMessageEnvelope message = value.message();
                if (message.messageType() == AgentMessageType.ANSWER
                        && requestMessageId.equals(message.causationId())
                        && !candidate.messageId().equals(message.messageId())) {
                    return "TEAM_SHUTDOWN_DECISION_CONFLICT";
                }
            }
        } catch (RuntimeException failure) {
            return "TEAM_SHUTDOWN_REJECTION_LOOKUP_FAILED";
        }
        return null;
    }

    private ProjectionState projectionState(StableId messageId) {
        List<AgentMessageRepository.AuditRecord> records;
        try {
            records = messages.findAudit(messageId);
        } catch (RuntimeException failure) {
            return ProjectionState.FAILED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_SHUTDOWN_REJECTION_ACCEPTED".equals(record.reasonCode()))) {
            return ProjectionState.ACCEPTED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_SHUTDOWN_REJECTION_CLAIMED".equals(record.reasonCode()))) {
            return ProjectionState.CLAIMED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_SHUTDOWN_REJECTION_FAILED".equals(record.reasonCode()))) {
            return ProjectionState.FAILED;
        }
        return ProjectionState.NONE;
    }

    private boolean recordProjection(StableId messageId,
                                     AgentMessageRepository.ProjectionOutcome outcome) {
        try {
            messages.recordCompatibilityProjection(messageId, outcome,
                    switch (outcome) {
                        case CLAIMED -> "TEAM_SHUTDOWN_REJECTION_CLAIMED";
                        case ACCEPTED -> "TEAM_SHUTDOWN_REJECTION_ACCEPTED";
                        case FAILED -> "TEAM_SHUTDOWN_REJECTION_FAILED";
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
        return new StableId("team-shutdown-rejection-evidence-" + shortDigest(messageId.value()));
    }

    private static String shortDigest(String value) {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(32);
            for (int i = 0; i < 16; i++) result.append(String.format("%02x", bytes[i]));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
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
