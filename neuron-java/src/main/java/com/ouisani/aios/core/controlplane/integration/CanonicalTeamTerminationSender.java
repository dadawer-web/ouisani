package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.team.TeamManager;
import com.ouisani.aios.core.team.TeamTerminationMessageSender;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Canonical sender for the one migrated {@code TeamManager#deleteTeam} leaf.
 *
 * <p>Each termination is first accepted by {@link AgentMessageService}, which
 * writes the immutable message, timeline event and outbox row.  Evidence is
 * then recorded by the same application boundary.  Only after both facts are
 * present does this class claim and project the legacy POISON_PILL through
 * {@link CanonicalTeamRegistryMessageGateway}.  The projection claim is
 * durable in the message audit ledger, so a recreated sender reports an
 * unresolved claim as in-doubt instead of sending a second signal.</p>
 */
public final class CanonicalTeamTerminationSender implements TeamTerminationMessageSender {

    private static final String SOURCE = "TeamManager#deleteTeam";
    private static final String EVIDENCE_KIND = "TEAM_TERMINATION";

    private final AgentMessageService messages;
    private final Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter;
    private final ArtifactEvidenceApplicationService evidence;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;
    private final Clock clock;

    public CanonicalTeamTerminationSender(AgentMessageService messages,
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
        this.clock = Objects.requireNonNull(clock, "termination clock must not be null");
    }

    public CanonicalTeamTerminationSender(AgentMessageService messages,
                                          ArtifactEvidenceApplicationService evidence,
                                          CanonicalTeamRegistryMessageGateway legacyGateway) {
        this(messages, evidence, legacyGateway, Clock.systemUTC());
    }

    @Override
    public DeliveryResult deliver(TeamManager.TeamState team,
                                  String requesterId,
                                  CanonicalTerminationContext context) {
        String invalid = validate(team, requesterId, context);
        if (invalid != null) return DeliveryResult.rejected(invalid, 0);

        int acceptedCount = 0;
        List<AgentMessageEnvelope> ordered = context.messages().values().stream()
                .sorted(Comparator.comparingLong(AgentMessageEnvelope::sequence)
                        .thenComparing(message -> message.messageId().value()))
                .toList();
        for (AgentMessageEnvelope message : ordered) {
            SendOutcome result = sendOne(message);
            if (!result.accepted()) {
                return DeliveryResult.rejected(result.reasonCode(), acceptedCount);
            }
            acceptedCount++;
        }
        return DeliveryResult.accepted(acceptedCount);
    }

    private SendOutcome sendOne(AgentMessageEnvelope message) {
        AgentMessageService.SendResult persisted;
        try {
            persisted = canonicalWriter.apply(message);
        } catch (RuntimeException failure) {
            return SendOutcome.rejected("TEAM_TERMINATION_CANONICAL_WRITE_FAILED");
        }
        if (persisted == null || persisted.messageId() == null
                || !message.messageId().equals(persisted.messageId())) {
            return SendOutcome.rejected("TEAM_TERMINATION_CANONICAL_RESULT_INVALID");
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return SendOutcome.rejected(safeReason(persisted.reasonCode(),
                    "TEAM_TERMINATION_CANONICAL_REJECTED"));
        }

        StableId evidenceId = evidenceId(message.messageId());
        ArtifactEvidenceApplicationService.EvidenceResult evidenceResult;
        try {
            evidenceResult = evidence.recordEvidence(new EvidenceRecord(
                    evidenceId, message.organizationId(), message.runId(),
                    null, null, message.delegationId(), null, null, null,
                    message.messageId(), null, EVIDENCE_KIND,
                    "canonical TeamManager termination control", message.createdAt()));
        } catch (RuntimeException failure) {
            evidenceResult = null;
        }
        if (evidenceResult == null
                || (evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.CREATED
                && evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT)) {
            return SendOutcome.rejected(evidenceResult == null || evidenceResult.error() == null
                    ? "TEAM_TERMINATION_EVIDENCE_GAP"
                    : safeReason(evidenceResult.error().code(), "TEAM_TERMINATION_EVIDENCE_GAP"));
        }

        ProjectionState previous = projectionState(message.messageId());
        if (previous == ProjectionState.ACCEPTED) {
            return SendOutcome.accepted("TEAM_TERMINATION_IDEMPOTENT");
        }
        if (previous == ProjectionState.CLAIMED || previous == ProjectionState.FAILED) {
            return SendOutcome.rejected("TEAM_TERMINATION_PROJECTION_IN_DOUBT");
        }
        if (!recordProjection(message.messageId(), AgentMessageRepository.ProjectionOutcome.CLAIMED)) {
            return SendOutcome.rejected("TEAM_TERMINATION_PROJECTION_CLAIM_FAILED");
        }

        CanonicalTeamRegistryMessageGateway.DeliveryResult projected;
        try {
            projected = legacyGateway.deliverAcceptedPoisonPill(message, persisted,
                    message.toAgentInstanceId().value());
        } catch (RuntimeException failure) {
            recordProjection(message.messageId(), AgentMessageRepository.ProjectionOutcome.FAILED);
            return SendOutcome.rejected("TEAM_TERMINATION_PROJECTION_FAILED");
        }
        if (projected == null
                || projected.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
            recordProjection(message.messageId(), AgentMessageRepository.ProjectionOutcome.FAILED);
            return SendOutcome.rejected(projected == null
                    ? "TEAM_TERMINATION_PROJECTION_FAILED"
                    : safeReason(projected.reasonCode(), "TEAM_TERMINATION_PROJECTION_GAP"));
        }
        if (!recordProjection(message.messageId(), AgentMessageRepository.ProjectionOutcome.ACCEPTED)) {
            return SendOutcome.rejected("TEAM_TERMINATION_PROJECTION_LEDGER_WRITE_FAILED");
        }
        return SendOutcome.accepted("TEAM_TERMINATION_DELIVERED");
    }

    private String validate(TeamManager.TeamState team, String requesterId,
                            CanonicalTerminationContext context) {
        if (team == null || requesterId == null || requesterId.isBlank()) {
            return "TEAM_TERMINATION_CONTEXT_REQUIRED";
        }
        if (context == null || context.messages().isEmpty()) {
            return "TEAM_TERMINATION_CONTEXT_REQUIRED";
        }
        Instant now = clock.instant();
        for (String memberId : team.members().keySet()) {
            AgentMessageEnvelope message = context.messageFor(memberId);
            if (message == null || message.messageType() != AgentMessageType.CONTROL
                    || !(message.payload() instanceof ControlPayload control)
                    || !ControlPayload.POISON_PILL.equals(control.command())
                    || message.fromAgentInstanceId() == null
                    || !requesterId.equals(message.fromAgentInstanceId().value())
                    || message.delegationId() == null
                    || message.createdAt().isAfter(now)) {
                return "TEAM_TERMINATION_CONTEXT_INVALID";
            }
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
                "TEAM_POISON_PILL_ACCEPTED".equals(record.reasonCode()))) {
            return ProjectionState.ACCEPTED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_POISON_PILL_CLAIMED".equals(record.reasonCode()))) {
            return ProjectionState.CLAIMED;
        }
        if (records.stream().anyMatch(record ->
                "TEAM_POISON_PILL_FAILED".equals(record.reasonCode()))) {
            return ProjectionState.FAILED;
        }
        return ProjectionState.NONE;
    }

    private boolean recordProjection(StableId messageId,
                                     AgentMessageRepository.ProjectionOutcome outcome) {
        try {
            messages.recordCompatibilityProjection(messageId, outcome,
                    switch (outcome) {
                        case CLAIMED -> "TEAM_POISON_PILL_CLAIMED";
                        case ACCEPTED -> "TEAM_POISON_PILL_ACCEPTED";
                        case FAILED -> "TEAM_POISON_PILL_FAILED";
                    }, SOURCE);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static StableId evidenceId(StableId messageId) {
        return new StableId("team-termination-evidence-" + messageId.value());
    }

    private static String safeReason(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String normalized = value.trim();
        return normalized.matches("[A-Z0-9_:-]{1,128}") ? normalized : fallback;
    }

    private enum ProjectionState { NONE, CLAIMED, ACCEPTED, FAILED }

    private record SendOutcome(boolean accepted, String reasonCode) {
        static SendOutcome accepted(String reasonCode) {
            return new SendOutcome(true, reasonCode);
        }

        static SendOutcome rejected(String reasonCode) {
            return new SendOutcome(false, reasonCode);
        }
    }
}
