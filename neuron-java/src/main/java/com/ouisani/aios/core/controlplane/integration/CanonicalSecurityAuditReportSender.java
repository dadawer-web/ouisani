package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.security.redteam.SecurityAuditReportMessageSender;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Canonical boundary for the experimental SecurityAuditor report sender.
 * Canonical AgentMessage/Evidence facts are written before a one-way legacy
 * TeamRegistry projection.  Projection claims make retry behavior explicit
 * across a process restart and never replay an unresolved delivery.
 */
public final class CanonicalSecurityAuditReportSender
        implements SecurityAuditReportMessageSender {

    private static final String SOURCE = "SecurityAuditorAgent.reportFindings";
    private static final String EVIDENCE_KIND = "SECURITY_AUDIT_REPORT";

    private final AgentMessageService messages;
    private final ArtifactEvidenceApplicationService evidence;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;
    private final Clock clock;

    public CanonicalSecurityAuditReportSender(
            AgentMessageService messages,
            ArtifactEvidenceApplicationService evidence,
            CanonicalTeamRegistryMessageGateway legacyGateway,
            Clock clock) {
        this.messages = Objects.requireNonNull(messages,
                "agent message service must not be null");
        this.evidence = Objects.requireNonNull(evidence,
                "artifact evidence service must not be null");
        this.legacyGateway = Objects.requireNonNull(legacyGateway,
                "legacy TeamRegistry gateway must not be null");
        this.clock = Objects.requireNonNull(clock,
                "security report clock must not be null");
    }

    public CanonicalSecurityAuditReportSender(
            AgentMessageService messages,
            ArtifactEvidenceApplicationService evidence,
            CanonicalTeamRegistryMessageGateway legacyGateway) {
        this(messages, evidence, legacyGateway, Clock.systemUTC());
    }

    @Override
    public DeliveryResult send(AgentMessageEnvelope reportMessage) {
        String invalid = validate(reportMessage);
        if (invalid != null) return DeliveryResult.rejected(invalid);
        if (reportMessage.createdAt().isAfter(clock.instant())) {
            return DeliveryResult.rejected("SECURITY_REPORT_CREATED_IN_FUTURE");
        }

        AgentMessageService.SendResult persisted;
        try {
            persisted = messages.send(reportMessage, SOURCE);
        } catch (RuntimeException failure) {
            return DeliveryResult.rejected("SECURITY_REPORT_CANONICAL_WRITE_FAILED");
        }
        if (persisted == null || persisted.messageId() == null
                || !reportMessage.messageId().equals(persisted.messageId())) {
            return DeliveryResult.rejected("SECURITY_REPORT_CANONICAL_RESULT_INVALID");
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return DeliveryResult.rejected(safeReason(persisted.reasonCode(),
                    "SECURITY_REPORT_CANONICAL_REJECTED"));
        }

        StableId evidenceId = evidenceId(reportMessage.messageId());
        ArtifactEvidenceApplicationService.EvidenceResult evidenceResult;
        try {
            evidenceResult = evidence.recordEvidence(new EvidenceRecord(
                    evidenceId,
                    reportMessage.organizationId(),
                    reportMessage.runId(),
                    null,
                    null,
                    reportMessage.delegationId(),
                    null,
                    null,
                    null,
                    reportMessage.messageId(),
                    null,
                    EVIDENCE_KIND,
                    "canonical SecurityAuditor structured result",
                    reportMessage.createdAt()));
        } catch (RuntimeException failure) {
            evidenceResult = null;
        }
        if (evidenceResult == null
                || (evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.CREATED
                && evidenceResult.outcome() != ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT)) {
            return new DeliveryResult(Outcome.EVIDENCE_GAP, reportMessage.messageId(), evidenceId,
                    evidenceResult == null || evidenceResult.error() == null
                            ? "SECURITY_REPORT_EVIDENCE_GAP"
                            : safeReason(evidenceResult.error().code(), "SECURITY_REPORT_EVIDENCE_GAP"));
        }

        ProjectionState previous = projectionState(reportMessage.messageId());
        if (previous == ProjectionState.ACCEPTED) {
            return new DeliveryResult(Outcome.DUPLICATE, reportMessage.messageId(), evidenceId,
                    "SECURITY_REPORT_IDEMPOTENT");
        }
        if (previous == ProjectionState.CLAIMED || previous == ProjectionState.FAILED) {
            return new DeliveryResult(Outcome.DELIVERY_FAILED, reportMessage.messageId(), evidenceId,
                    "SECURITY_REPORT_PROJECTION_IN_DOUBT");
        }
        // A duplicate canonical append with no accepted claim is not proof that
        // the old projection happened.  Do not replay it blindly.
        if (persisted.outcome() == AgentMessageService.Outcome.DUPLICATE) {
            return new DeliveryResult(Outcome.DELIVERY_FAILED, reportMessage.messageId(), evidenceId,
                    "SECURITY_REPORT_DUPLICATE_PROJECTION_UNCERTAIN");
        }
        if (!recordProjection(reportMessage.messageId(),
                AgentMessageRepository.ProjectionOutcome.CLAIMED)) {
            return new DeliveryResult(Outcome.DELIVERY_FAILED, reportMessage.messageId(), evidenceId,
                    "SECURITY_REPORT_PROJECTION_CLAIM_FAILED");
        }

        CanonicalTeamRegistryMessageGateway.DeliveryResult projected;
        try {
            projected = legacyGateway.deliverAccepted(reportMessage, persisted);
        } catch (RuntimeException failure) {
            recordProjection(reportMessage.messageId(), AgentMessageRepository.ProjectionOutcome.FAILED);
            return new DeliveryResult(Outcome.DELIVERY_FAILED, reportMessage.messageId(), evidenceId,
                    "SECURITY_REPORT_PROJECTION_FAILED");
        }
        if (projected == null
                || projected.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
            recordProjection(reportMessage.messageId(), AgentMessageRepository.ProjectionOutcome.FAILED);
            return new DeliveryResult(Outcome.DELIVERY_FAILED, reportMessage.messageId(), evidenceId,
                    projected == null ? "SECURITY_REPORT_PROJECTION_FAILED"
                            : safeReason(projected.reasonCode(), "SECURITY_REPORT_PROJECTION_GAP"));
        }
        if (!recordProjection(reportMessage.messageId(),
                AgentMessageRepository.ProjectionOutcome.ACCEPTED)) {
            return new DeliveryResult(Outcome.DELIVERY_FAILED, reportMessage.messageId(), evidenceId,
                    "SECURITY_REPORT_PROJECTION_LEDGER_WRITE_FAILED");
        }
        return new DeliveryResult(Outcome.SENT, reportMessage.messageId(), evidenceId,
                "SECURITY_REPORT_PUBLISHED");
    }

    private ProjectionState projectionState(StableId messageId) {
        List<AgentMessageRepository.AuditRecord> audit;
        try {
            audit = messages.findAudit(messageId);
        } catch (RuntimeException failure) {
            return ProjectionState.FAILED;
        }
        if (audit.stream().anyMatch(value ->
                "SECURITY_REPORT_PROJECTION_ACCEPTED".equals(value.reasonCode()))) {
            return ProjectionState.ACCEPTED;
        }
        if (audit.stream().anyMatch(value ->
                "SECURITY_REPORT_PROJECTION_CLAIMED".equals(value.reasonCode()))) {
            return ProjectionState.CLAIMED;
        }
        if (audit.stream().anyMatch(value ->
                "SECURITY_REPORT_PROJECTION_FAILED".equals(value.reasonCode()))) {
            return ProjectionState.FAILED;
        }
        return ProjectionState.NONE;
    }

    private boolean recordProjection(StableId messageId,
                                     AgentMessageRepository.ProjectionOutcome outcome) {
        try {
            messages.recordCompatibilityProjection(messageId, outcome,
                    switch (outcome) {
                        case CLAIMED -> "SECURITY_REPORT_PROJECTION_CLAIMED";
                        case ACCEPTED -> "SECURITY_REPORT_PROJECTION_ACCEPTED";
                        case FAILED -> "SECURITY_REPORT_PROJECTION_FAILED";
                    }, SOURCE);
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static String validate(AgentMessageEnvelope message) {
        if (message == null) return "SECURITY_REPORT_CANONICAL_CONTEXT_REQUIRED";
        if (message.messageType() != AgentMessageType.RESULT
                || message.toAgentInstanceId() == null
                || message.fromAgentInstanceId() == null
                || message.delegationId() == null
                || message.causationId() == null
                || message.correlationId() == null) {
            return "SECURITY_REPORT_CONTEXT_INVALID";
        }
        return null;
    }

    private static StableId evidenceId(StableId messageId) {
        return new StableId("security-audit-report-evidence-" + shortDigest(messageId.value()));
    }

    private static String shortDigest(String value) {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(32);
            for (int i = 0; i < 16; i++) result.append(String.format("%02x", bytes[i]));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SECURITY_REPORT_EVIDENCE_ID_UNAVAILABLE");
        }
    }

    private static String safeReason(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String normalized = value.trim();
        return normalized.matches("[A-Z0-9_:-]{1,128}") ? normalized : fallback;
    }

    private enum ProjectionState { NONE, CLAIMED, ACCEPTED, FAILED }
}
