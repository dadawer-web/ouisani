package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.team.AgentMailbox;
import com.ouisani.aios.core.team.MailMessage;

import java.util.Objects;

/**
 * One-way compatibility projection from the canonical structured message to
 * the pre-control-plane in-process mailbox.  The legacy mailbox is deliberately
 * not a source of truth: it receives a stable JSON DTO and cannot change the
 * persisted envelope, sequence, delegation, or delivery facts.
 */
public final class LegacyAgentMailboxProjection {

    /** Projects one already-accepted message into an existing legacy mailbox. */
    public ProjectionResult project(AgentMessageEnvelope message, AgentMailbox mailbox) {
        Objects.requireNonNull(message, "message must not be null");
        Objects.requireNonNull(mailbox, "mailbox must not be null");

        String receiver = message.toAgentInstanceId() != null
                ? message.toAgentInstanceId().value()
                : "role:" + message.toRole().value();
        MailMessage legacy = new MailMessage(
                message.fromAgentInstanceId().value(), receiver,
                legacyType(message.messageType()),
                AgentMessageCodec.encode(message),
                priority(message.messageType()));
        boolean delivered = mailbox.deliverCanonical(legacy,
                new AgentMailbox.CanonicalDelivery(
                        message.messageId().value(),
                        message.organizationId().value(),
                        message.runId().value(),
                        message.fromAgentInstanceId().value(),
                        receiver,
                        message.sequence()));
        if (!delivered) {
            throw new IllegalStateException("LEGACY_MAILBOX_CANONICAL_DELIVERY_REJECTED");
        }
        return new ProjectionResult(message.messageId().value(), legacy.getMessageId(),
                receiver, legacy.getType());
    }

    private static MailMessage.MessageType legacyType(AgentMessageType type) {
        return switch (type) {
            case TASK_HANDOFF -> MailMessage.MessageType.TASK_ASSIGN;
            case RESULT, CONTROL -> MailMessage.MessageType.STATUS_UPDATE;
            case QUESTION -> MailMessage.MessageType.QUESTION;
            case ANSWER -> MailMessage.MessageType.REPLY;
        };
    }

    private static MailMessage.Priority priority(AgentMessageType type) {
        return type == AgentMessageType.CONTROL
                ? MailMessage.Priority.HIGH : MailMessage.Priority.NORMAL;
    }

    public record ProjectionResult(String sourceMessageId,
                                   String legacyMessageId,
                                   String receiverId,
                                   MailMessage.MessageType legacyType) {
        public ProjectionResult {
            sourceMessageId = requireText(sourceMessageId, "source message id");
            legacyMessageId = requireText(legacyMessageId, "legacy message id");
            receiverId = requireText(receiverId, "receiver id");
            legacyType = Objects.requireNonNull(legacyType, "legacy type must not be null");
        }

        private static String requireText(String value, String field) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
            return value;
        }
    }
}
