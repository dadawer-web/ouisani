package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.a2a.A2aMessage;
import com.ouisani.aios.core.a2a.A2aProtocol;
import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.team.AgentMailbox;
import com.ouisani.aios.core.team.TeamRegistry;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Objects;

/**
 * Inbound A2A adapter for the canonical, persisted AgentMessage service.
 *
 * <p>A2A is a transport envelope, not a second message lifecycle.  A payload
 * that looks like a canonical envelope is decoded and submitted to
 * {@link AgentMessageService}; it is never allowed to fall back to the old
 * mailbox when validation or authorization fails.  Accepted messages may be
 * projected one way into a legacy mailbox for old agents.  The mailbox is
 * therefore a compatibility view, not the source of truth.</p>
 */
public final class StructuredA2aMessageIngress {

    private static final String SOURCE = "a2a-ingress";

    private final CanonicalSender sender;
    private final AcceptedMessageProjector acceptedMessageProjector;
    /** Optional canonical evidence writer owned by the server composition. */
    private final EvidenceWriter evidenceWriter;

    /**
     * Production composition: canonical persistence plus the explicit
     * canonical-to-TeamRegistry gateway.  The gateway is reached only after
     * AgentMessageService reports SENT.
     */
    public StructuredA2aMessageIngress(AgentMessageService service) {
        this(service, null);
    }

    /**
     * Production composition with the same metadata/evidence fact source as
     * AdapterExecutionService.  A message is not a Tool Action, so this
     * boundary records the AgentMessage reference without fabricating an
     * Action Ledger row; a true governed Action must still enter through the
     * GovernedToolExecutor/Action Ledger boundary.
     */
    public StructuredA2aMessageIngress(AgentMessageService service,
                                       ArtifactEvidenceApplicationService evidence) {
        Objects.requireNonNull(service, "agent message service must not be null");
        CanonicalTeamRegistryMessageGateway gateway =
                new CanonicalTeamRegistryMessageGateway(TeamRegistry.getInstance());
        this.sender = service::send;
        this.acceptedMessageProjector = gateway::deliverAccepted;
        this.evidenceWriter = evidence == null ? null : evidence::recordEvidence;
    }

    /** Injectable constructor used by offline conformance tests and local composition. */
    public StructuredA2aMessageIngress(CanonicalSender sender,
                                       LegacyAgentMailboxProjection legacyProjection,
                                       LegacyMailboxResolver legacyMailboxResolver) {
        Objects.requireNonNull(sender, "canonical sender must not be null");
        Objects.requireNonNull(legacyProjection,
                "legacy projection must not be null");
        Objects.requireNonNull(legacyMailboxResolver,
                "legacy mailbox resolver must not be null");
        this.sender = sender;
        this.acceptedMessageProjector = (envelope, result) -> {
            if (envelope.toAgentInstanceId() == null) {
                return CanonicalTeamRegistryMessageGateway.DeliveryResult
                        .rejected(envelope.messageId(), "A2A_CANONICAL_SENT_NO_LEGACY_TARGET");
            }
            AgentMailbox mailbox = legacyMailboxResolver.find(envelope.toAgentInstanceId().value());
            if (mailbox == null) {
                return CanonicalTeamRegistryMessageGateway.DeliveryResult
                        .rejected(envelope.messageId(), "A2A_CANONICAL_SENT_LEGACY_TARGET_NOT_FOUND");
            }
            try {
                legacyProjection.project(envelope, mailbox);
                return new CanonicalTeamRegistryMessageGateway.DeliveryResult(
                        CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED,
                        envelope.messageId(), envelope.toAgentInstanceId().value(),
                        "A2A_CANONICAL_SENT_AND_PROJECTED");
            } catch (RuntimeException failure) {
                return CanonicalTeamRegistryMessageGateway.DeliveryResult.rejected(
                        envelope.messageId(), "A2A_LEGACY_PROJECTION_FAILED");
            }
        };
        this.evidenceWriter = null;
    }

    /**
     * Returns true for a canonical-looking payload, including malformed
     * canonical JSON.  This distinction is deliberate: malformed structured
     * input must be rejected, not reinterpreted by the legacy path.
     */
    public boolean accepts(A2aMessage message) {
        if (message == null || message.getPayload() == null) return false;
        String payload = message.getPayload().trim();
        return payload.startsWith("{")
                && payload.contains("\"schemaVersion\"")
                && payload.contains("\"messageId\"");
    }

    /** Validates, persists, publishes, and optionally compatibility-projects one inbound message. */
    public IngestResult ingest(A2aMessage message) {
        if (!accepts(message)) {
            return new IngestResult(Status.NOT_STRUCTURED, null, "A2A_PAYLOAD_NOT_STRUCTURED", false);
        }

        final AgentMessageEnvelope envelope;
        try {
            envelope = AgentMessageCodec.decode(message.getPayload());
        } catch (RuntimeException invalid) {
            return new IngestResult(Status.REJECTED, null,
                    "A2A_CANONICAL_ENVELOPE_INVALID", false);
        }

        String identityFailure = validateTransportIdentity(message, envelope);
        if (identityFailure != null) {
            return new IngestResult(Status.REJECTED, envelope.messageId(), identityFailure, false);
        }

        AgentMessageService.SendResult result;
        try {
            result = sender.submit(envelope, SOURCE);
        } catch (RuntimeException failure) {
            return new IngestResult(Status.REJECTED, envelope.messageId(),
                    "A2A_CANONICAL_SEND_FAILED", false);
        }

        if (result.outcome() == AgentMessageService.Outcome.DUPLICATE) {
            EvidenceResult evidence = writeEvidence(envelope);
            if (!evidence.ready()) {
                return new IngestResult(Status.DUPLICATE, envelope.messageId(),
                        "A2A_EVIDENCE_GAP", false);
            }
            // A duplicate must not create a second legacy delivery either.
            return new IngestResult(Status.DUPLICATE, envelope.messageId(),
                    "A2A_MESSAGE_DUPLICATE", false);
        }
        if (result.outcome() != AgentMessageService.Outcome.SENT) {
            return new IngestResult(Status.REJECTED, envelope.messageId(),
                    normalizeReason(result.reasonCode(), "A2A_CANONICAL_SEND_REJECTED"), false);
        }

        EvidenceResult evidence = writeEvidence(envelope);
        if (!evidence.ready()) {
            // Canonical persistence succeeded, but the compatibility
            // projection must wait for a reverse-linkable evidence row.  The
            // durable message remains the fact source and is never replayed
            // directly through the old mailbox.
            return new IngestResult(Status.ACCEPTED, envelope.messageId(),
                    "A2A_EVIDENCE_GAP", false);
        }

        CanonicalTeamRegistryMessageGateway.DeliveryResult projection =
                acceptedMessageProjector.project(envelope, result);
        if (projection.status() == CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
            return new IngestResult(Status.ACCEPTED, envelope.messageId(),
                    projection.reasonCode(), true);
        }
        // Canonical persistence has already succeeded; surface the
        // compatibility projection gap without replaying the message.
        return new IngestResult(Status.ACCEPTED, envelope.messageId(),
                projection.reasonCode(), false);
    }

    private EvidenceResult writeEvidence(AgentMessageEnvelope envelope) {
        EvidenceWriter writer = evidenceWriter;
        if (writer == null) return EvidenceResult.notConfigured();
        try {
            ArtifactEvidenceApplicationService.EvidenceResult result = writer.write(
                    new EvidenceRecord(
                            evidenceId(envelope.messageId()), envelope.organizationId(),
                            envelope.runId(), null, null, envelope.delegationId(), null, null,
                            null, envelope.messageId(), null, "A2A_MESSAGE_INGRESS",
                            "canonical A2A " + envelope.messageType().name()
                                    + " accepted; payload retained by message fact source",
                            envelope.createdAt()));
            return result == null ? EvidenceResult.failed() : new EvidenceResult(
                    result.outcome() == ArtifactEvidenceApplicationService.Outcome.CREATED
                            || result.outcome() == ArtifactEvidenceApplicationService.Outcome.IDEMPOTENT);
        } catch (RuntimeException failure) {
            return EvidenceResult.failed();
        }
    }

    private static StableId evidenceId(StableId messageId) {
        String hash = UUID.nameUUIDFromBytes(
                ("a2a-message-evidence|" + messageId.value())
                        .getBytes(StandardCharsets.UTF_8)).toString();
        return new StableId("a2a-message-evidence-" + hash);
    }

    private static String validateTransportIdentity(A2aMessage message,
                                                     AgentMessageEnvelope envelope) {
        if (message.getType() != A2aProtocol.MessageType.TASK_DELEGATE
                && message.getType() != A2aProtocol.MessageType.TASK_RESULT
                && message.getType() != A2aProtocol.MessageType.BROADCAST
                && message.getType() != A2aProtocol.MessageType.AGENT_MESSAGE) {
            return "A2A_CANONICAL_TYPE_NOT_DELIVERABLE";
        }
        if (message.getSenderAgentId() == null || message.getSenderAgentId().isBlank()
                || !envelope.fromAgentInstanceId().value().equals(message.getSenderAgentId())) {
            return "A2A_SOURCE_ID_MISMATCH";
        }
        if (envelope.toAgentInstanceId() != null
                && (message.getTargetAgentId() == null
                || !envelope.toAgentInstanceId().value().equals(message.getTargetAgentId()))) {
            return "A2A_TARGET_ID_MISMATCH";
        }
        return null;
    }

    private static String normalizeReason(String reason, String fallback) {
        if (reason == null || reason.isBlank() || !reason.matches("[A-Z0-9_]+")) return fallback;
        return reason;
    }

    @FunctionalInterface
    public interface CanonicalSender {
        AgentMessageService.SendResult submit(AgentMessageEnvelope message, String source);
    }

    @FunctionalInterface
    public interface LegacyMailboxResolver {
        AgentMailbox find(String agentInstanceId);
    }

    @FunctionalInterface
    private interface AcceptedMessageProjector {
        CanonicalTeamRegistryMessageGateway.DeliveryResult project(
                AgentMessageEnvelope envelope, AgentMessageService.SendResult canonicalResult);
    }

    @FunctionalInterface
    private interface EvidenceWriter {
        ArtifactEvidenceApplicationService.EvidenceResult write(EvidenceRecord evidence);
    }

    private record EvidenceResult(boolean ready) {
        private static EvidenceResult notConfigured() {
            return new EvidenceResult(true);
        }

        private static EvidenceResult failed() {
            return new EvidenceResult(false);
        }
    }

    public enum Status { NOT_STRUCTURED, ACCEPTED, DUPLICATE, REJECTED }

    public record IngestResult(Status status, StableId messageId, String reasonCode,
                               boolean legacyProjected) {
        public IngestResult {
            status = Objects.requireNonNull(status, "ingest status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "ingest reason must not be null");
            if (legacyProjected && status != Status.ACCEPTED) {
                throw new IllegalArgumentException("only accepted messages may be projected");
            }
        }
    }
}
