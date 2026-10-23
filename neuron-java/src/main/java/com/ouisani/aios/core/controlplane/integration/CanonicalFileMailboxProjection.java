package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.CanonicalFileMailboxProjectionRepository;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.team.FileMailboxBackend;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Explicit bridge from the canonical AgentMessage fact source to the optional
 * file transport used by separate local JVMs.
 *
 * <p>The bridge never accepts a legacy {@code MailMessage}.  Publication
 * requires a matching accepted canonical result, persists a projection claim,
 * and writes a deterministic file.  Consumption claims the durable row before
 * invoking the caller; a restart therefore skips a message already handed to a
 * process instead of automatically repeating a possible side effect.  A
 * failed callback is recorded as FAILED and requires a new, explicitly
 * authorized message/reassignment; there is no hidden retry loop.</p>
 */
public final class CanonicalFileMailboxProjection {

    private static final String SOURCE = "canonical-file-mailbox";

    private final AgentMessageService messages;
    private final FileMailboxBackend transport;
    private final CanonicalFileMailboxProjectionRepository ledger;
    private final Clock clock;

    public CanonicalFileMailboxProjection(AgentMessageService messages,
                                          FileMailboxBackend transport,
                                          Clock clock) {
        this.messages = Objects.requireNonNull(messages, "agent message service must not be null");
        this.transport = Objects.requireNonNull(transport, "file mailbox transport must not be null");
        this.ledger = new CanonicalFileMailboxProjectionRepository(messages.repository().database());
        this.clock = Objects.requireNonNull(clock, "projection clock must not be null");
    }

    /**
     * Publishes one previously admitted canonical message to a receiver's
     * file queue.  The receiver must be an AgentInstance target, not a role.
     */
    public Result publish(AgentMessageEnvelope message,
                          AgentMessageService.SendResult canonicalResult) {
        if (message == null || canonicalResult == null) {
            return Result.rejected(null, "FILE_MAILBOX_CANONICAL_CONTEXT_MISSING");
        }
        if (canonicalResult.messageId() == null
                || !message.messageId().equals(canonicalResult.messageId())) {
            return Result.rejected(message.messageId(), "FILE_MAILBOX_CANONICAL_ID_MISMATCH");
        }
        if (canonicalResult.outcome() != AgentMessageService.Outcome.SENT
                && canonicalResult.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return Result.rejected(message.messageId(), "FILE_MAILBOX_CANONICAL_NOT_ACCEPTED");
        }
        if (message.toAgentInstanceId() == null) {
            return Result.rejected(message.messageId(), "FILE_MAILBOX_AGENT_TARGET_REQUIRED");
        }

        AgentMessageRepository.StoredMessage stored = messages.find(message.messageId()).orElse(null);
        if (stored == null || !stored.message().equals(message)) {
            return Result.rejected(message.messageId(), "FILE_MAILBOX_CANONICAL_FACT_MISMATCH");
        }
        String receiverId = message.toAgentInstanceId().value();
        CanonicalFileMailboxProjectionRepository.Claim claim = ledger.claimPublication(
                message.messageId(), message.organizationId(), message.runId(), receiverId,
                clock.instant());
        if (claim.status() == CanonicalFileMailboxProjectionRepository.Status.DUPLICATE) {
            return Result.duplicate(message.messageId(), claim.reasonCode());
        }
        if (claim.status() != CanonicalFileMailboxProjectionRepository.Status.CLAIMED
                && claim.status() != CanonicalFileMailboxProjectionRepository.Status.RETRY) {
            return Result.rejected(message.messageId(), claim.reasonCode());
        }

        FileMailboxBackend.CanonicalWriteResult written = transport.writeCanonicalEnvelope(
                receiverId, message.messageId().value(), AgentMessageCodec.encode(message));
        if (written.status() == FileMailboxBackend.Status.REJECTED) {
            ledger.markPublicationFailed(message.messageId(), written.reasonCode(), clock.instant());
            messages.recordCompatibilityProjection(message.messageId(),
                    AgentMessageRepository.ProjectionOutcome.FAILED, written.reasonCode(), SOURCE);
            return Result.rejected(message.messageId(), written.reasonCode());
        }

        ledger.markPublished(message.messageId(), clock.instant());
        messages.recordCompatibilityProjection(message.messageId(),
                AgentMessageRepository.ProjectionOutcome.ACCEPTED, written.reasonCode(), SOURCE);
        return written.status() == FileMailboxBackend.Status.DUPLICATE
                ? Result.duplicate(message.messageId(), written.reasonCode())
                : Result.published(message.messageId());
    }

    /**
     * Consumes canonical files once.  Files that fail validation remain on
     * disk for inspection and are never reinterpreted as legacy MailMessage.
     */
    public DrainResult drain(String receiverId, Consumer<AgentMessageEnvelope> consumer) {
        Objects.requireNonNull(receiverId, "receiver id must not be null");
        Objects.requireNonNull(consumer, "canonical consumer must not be null");
        int consumed = 0;
        int duplicates = 0;
        int rejected = 0;
        for (FileMailboxBackend.CanonicalFile file : transport.readCanonicalEnvelopes(receiverId)) {
            final AgentMessageEnvelope message;
            try {
                message = AgentMessageCodec.decode(file.payload());
            } catch (RuntimeException invalid) {
                rejected++;
                continue;
            }
            if (message.toAgentInstanceId() == null
                    || !receiverId.equals(message.toAgentInstanceId().value())) {
                rejected++;
                continue;
            }
            AgentMessageRepository.StoredMessage stored = messages.find(message.messageId()).orElse(null);
            if (stored == null || !stored.message().equals(message)) {
                rejected++;
                continue;
            }
            CanonicalFileMailboxProjectionRepository.Claim claim = ledger.claimConsumption(
                    message.messageId(), message.organizationId(), message.runId(), receiverId,
                    clock.instant());
            if (claim.status() == CanonicalFileMailboxProjectionRepository.Status.DUPLICATE) {
                transport.ackCanonicalEnvelope(receiverId, message.messageId().value());
                duplicates++;
                continue;
            }
            if (claim.status() != CanonicalFileMailboxProjectionRepository.Status.CLAIMED) {
                rejected++;
                continue;
            }
            try {
                consumer.accept(message);
                transport.ackCanonicalEnvelope(receiverId, message.messageId().value());
                messages.recordCompatibilityProjection(message.messageId(),
                        AgentMessageRepository.ProjectionOutcome.ACCEPTED,
                        "FILE_MAILBOX_CONSUMED", SOURCE);
                consumed++;
            } catch (RuntimeException failure) {
                ledger.markConsumptionFailed(message.messageId(),
                        "FILE_MAILBOX_CONSUMER_FAILED", clock.instant());
                messages.recordCompatibilityProjection(message.messageId(),
                        AgentMessageRepository.ProjectionOutcome.FAILED,
                        "FILE_MAILBOX_CONSUMER_FAILED", SOURCE);
                rejected++;
            }
        }
        return new DrainResult(consumed, duplicates, rejected);
    }

    public CanonicalFileMailboxProjectionRepository ledger() {
        return ledger;
    }

    public record Result(Status status, com.ouisani.aios.core.controlplane.domain.common.StableId messageId,
                         String reasonCode) {
        public Result {
            status = Objects.requireNonNull(status);
            reasonCode = Objects.requireNonNull(reasonCode);
        }

        static Result published(com.ouisani.aios.core.controlplane.domain.common.StableId id) {
            return new Result(Status.PUBLISHED, id, "FILE_MAILBOX_PUBLISHED");
        }

        static Result duplicate(com.ouisani.aios.core.controlplane.domain.common.StableId id,
                                String reason) {
            return new Result(Status.DUPLICATE, id, reason);
        }

        static Result rejected(com.ouisani.aios.core.controlplane.domain.common.StableId id,
                               String reason) {
            return new Result(Status.REJECTED, id, reason);
        }
    }

    public enum Status { PUBLISHED, DUPLICATE, REJECTED }

    public record DrainResult(int consumed, int duplicates, int rejected) {
        public DrainResult {
            if (consumed < 0 || duplicates < 0 || rejected < 0) {
                throw new IllegalArgumentException("drain counts must not be negative");
            }
        }
    }
}
