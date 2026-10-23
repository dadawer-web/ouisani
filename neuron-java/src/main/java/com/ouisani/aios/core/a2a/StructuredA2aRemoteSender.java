package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Canonical-only outbound A2A sender.
 *
 * <p>This is the migration boundary for action-bearing remote senders.  It
 * accepts an immutable {@link AgentMessageEnvelope}, persists/authorizes it
 * through {@link AgentMessageService}, claims the durable remote event ledger,
 * and only then hands an {@link A2aMessage} to the signed bounded transport.
 * There is deliberately no overload accepting free-form text or
 * {@code MailMessage}; callers without a Run/identity/delegation context are
 * rejected instead of being assigned synthetic context.</p>
 */
public final class StructuredA2aRemoteSender {

    private static final String SOURCE = "a2a-remote-egress";

    private final A2aFederation federation;
    private final CanonicalSender canonicalMessages;
    private final SqliteA2aRemoteBoundaryRepository eventLedger;
    private final Clock clock;

    public StructuredA2aRemoteSender(A2aFederation federation,
                                      AgentMessageService canonicalMessages,
                                      SqliteA2aRemoteBoundaryRepository eventLedger,
                                      Clock clock) {
        this(federation, canonicalMessages::send, eventLedger, clock);
    }

    StructuredA2aRemoteSender(A2aFederation federation,
                              CanonicalSender canonicalMessages,
                              SqliteA2aRemoteBoundaryRepository eventLedger,
                              Clock clock) {
        this.federation = Objects.requireNonNull(federation, "A2A federation must not be null");
        this.canonicalMessages = Objects.requireNonNull(canonicalMessages,
                "canonical message service must not be null");
        this.eventLedger = Objects.requireNonNull(eventLedger,
                "A2A event ledger must not be null");
        this.clock = Objects.requireNonNull(clock, "A2A sender clock must not be null");
    }

    /** Sends to a concrete AgentInstance or to the role encoded by the envelope. */
    public CompletableFuture<SendResult> send(AgentMessageEnvelope envelope,
                                              String targetNodeId) {
        return send(envelope, targetNodeId,
                envelope == null || envelope.toAgentInstanceId() == null
                        ? null : envelope.toAgentInstanceId().value());
    }

    /**
     * Sends one canonical envelope.  The target agent override is only a
     * transport projection; it may not disagree with the envelope scope.
     */
    public CompletableFuture<SendResult> send(AgentMessageEnvelope envelope,
                                              String targetNodeId,
                                              String targetAgentId) {
        if (envelope == null) return completed(null, "A2A_ENVELOPE_MISSING", SendStatus.REJECTED);
        String targetFailure = validateTarget(envelope, targetNodeId, targetAgentId);
        if (targetFailure != null) return completed(envelope.messageId(), targetFailure, SendStatus.REJECTED);

        String projectedTargetAgent = normalizeOptional(targetAgentId);
        Instant now = clock.instant();
        A2aMessage wire = new A2aMessage(
                envelope.messageId().value(),
                A2aProtocol.MessageType.AGENT_MESSAGE,
                federation.getLocalNodeId(),
                envelope.fromAgentInstanceId().value(),
                targetNodeId,
                projectedTargetAgent,
                AgentMessageCodec.encode(envelope),
                null,
                now.toEpochMilli(),
                A2aProtocol.PROTOCOL_VERSION,
                envelope.messageId().value(),
                envelope.runId().value());

        SqliteA2aRemoteBoundaryRepository.EventClaim claim;
        try {
            claim = eventLedger.beginEvent(wire.getEventId(), wire.getSenderNodeId(),
                    wire.getRunId(), wire.getMessageId(), now);
        } catch (RuntimeException failure) {
            return completed(envelope.messageId(), "A2A_EVENT_LEDGER_UNAVAILABLE", SendStatus.REJECTED);
        }
        switch (claim.status()) {
            case DUPLICATE ->
                    { return completed(envelope.messageId(), claim.reasonCode(), SendStatus.DUPLICATE); }
            case CONFLICT, REJECTED ->
                    { return completed(envelope.messageId(), claim.reasonCode(), SendStatus.REJECTED); }
            case ACCEPTED_FOR_PROCESSING, RETRY -> { }
            default ->
                    { return completed(envelope.messageId(), "A2A_EVENT_CLAIM_INVALID", SendStatus.REJECTED); }
        }

        AgentMessageService.SendResult persisted;
        try {
            persisted = canonicalMessages.send(envelope, SOURCE);
        } catch (RuntimeException failure) {
            finish(wire, SqliteA2aRemoteBoundaryRepository.EventState.REJECTED,
                    "A2A_CANONICAL_PERSIST_FAILED");
            return completed(envelope.messageId(), "A2A_CANONICAL_PERSIST_FAILED", SendStatus.REJECTED);
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT
                && persisted.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            String reason = safeReason(persisted.reasonCode(), "A2A_CANONICAL_SEND_REJECTED");
            finish(wire, SqliteA2aRemoteBoundaryRepository.EventState.REJECTED, reason);
            return completed(envelope.messageId(), reason, SendStatus.REJECTED);
        }

        return federation.sendStructuredTransport(wire).handle((transport, failure) -> {
            if (failure != null || transport == null) {
                // Keep PENDING so a later process can retry the same event.
                return new SendResult(SendStatus.RETRYABLE_FAILURE, envelope.messageId(),
                        "A2A_REMOTE_SEND_UNKNOWN", 0);
            }
            return switch (transport.status()) {
                case ACCEPTED -> finishAndReturn(wire, envelope.messageId(),
                        SendStatus.SENT, "A2A_REMOTE_ACCEPTED", transport.attempts());
                case REJECTED -> finishAndReturn(wire, envelope.messageId(),
                        SendStatus.REJECTED, transport.reasonCode(), transport.attempts());
                case FAILED, TIMEOUT -> new SendResult(SendStatus.RETRYABLE_FAILURE,
                        envelope.messageId(), transport.reasonCode(), transport.attempts());
            };
        });
    }

    private SendResult finishAndReturn(A2aMessage wire, StableId messageId,
                                       SendStatus status, String reason, int attempts) {
        if (!finish(wire, status == SendStatus.SENT
                        ? SqliteA2aRemoteBoundaryRepository.EventState.ACCEPTED
                        : SqliteA2aRemoteBoundaryRepository.EventState.REJECTED, reason)) {
            return new SendResult(SendStatus.RETRYABLE_FAILURE, messageId,
                    "A2A_EVENT_LEDGER_FINALIZE_FAILED", attempts);
        }
        return new SendResult(status, messageId, safeReason(reason, "A2A_REMOTE_RESULT"), attempts);
    }

    private boolean finish(A2aMessage wire,
                           SqliteA2aRemoteBoundaryRepository.EventState state,
                           String reason) {
        try {
            return eventLedger.finishEvent(wire.getEventId(), wire.getSenderNodeId(),
                    wire.getRunId(), wire.getMessageId(), state, reason, clock.instant()).status()
                    == SqliteA2aRemoteBoundaryRepository.Status.COMPLETED;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static String validateTarget(AgentMessageEnvelope envelope, String targetNodeId,
                                         String targetAgentId) {
        if (!safeId(targetNodeId)) return "A2A_TARGET_NODE_INVALID";
        String normalizedTargetAgent = normalizeOptional(targetAgentId);
        if (envelope.toAgentInstanceId() != null && normalizedTargetAgent != null
                && !envelope.toAgentInstanceId().value().equals(normalizedTargetAgent)) {
            return "A2A_TARGET_AGENT_MISMATCH";
        }
        return null;
    }

    private static boolean safeId(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    }

    private static String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String safeReason(String value, String fallback) {
        return value != null && value.matches("[A-Z0-9_:-]{1,128}") ? value : fallback;
    }

    private static CompletableFuture<SendResult> completed(StableId messageId, String reason,
                                                            SendStatus status) {
        return CompletableFuture.completedFuture(new SendResult(status, messageId,
                safeReason(reason, "A2A_REMOTE_REJECTED"), 0));
    }

    public record SendResult(SendStatus status, StableId messageId, String reasonCode,
                             int attempts) {
        public SendResult {
            status = Objects.requireNonNull(status, "A2A send status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "A2A send reason must not be null");
            if (attempts < 0) throw new IllegalArgumentException("attempt count must not be negative");
        }
    }

    public enum SendStatus { SENT, DUPLICATE, REJECTED, RETRYABLE_FAILURE }

    @FunctionalInterface
    interface CanonicalSender {
        AgentMessageService.SendResult send(AgentMessageEnvelope message, String source);
    }
}
