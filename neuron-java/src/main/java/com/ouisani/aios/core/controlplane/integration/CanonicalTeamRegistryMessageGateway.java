package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.team.MailMessage;
import com.ouisani.aios.core.team.TeamRegistry;

import java.util.Objects;

/**
 * One-way boundary from the canonical message service to the old TeamRegistry.
 *
 * <p>This adapter accepts only an envelope that has already been accepted by
 * {@link AgentMessageService}.  It has no overload accepting {@link
 * MailMessage}; callers therefore cannot use this boundary to invent a
 * missing organization, run, agent-instance, or delegation context.  The
 * legacy registry is a delivery compatibility view, not a source of truth.</p>
 */
public final class CanonicalTeamRegistryMessageGateway {

    private final LegacyDispatcher dispatcher;

    /** Production composition around the existing in-process registry. */
    public CanonicalTeamRegistryMessageGateway(TeamRegistry registry) {
        Objects.requireNonNull(registry, "team registry must not be null");
        this.dispatcher = new LegacyDispatcher() {
            @Override
            public boolean isOnline(String agentId) {
                return registry.isOnline(agentId);
            }

            @Override
            public boolean dispatchAccepted(MailMessage message,
                                             AgentMessageEnvelope canonicalMessage) {
                if (canonicalMessage == null) {
                    return false;
                }
                return registry.dispatchAfterCanonicalProjection(message,
                        new TeamRegistry.CanonicalProjection(
                                canonicalMessage.messageId().value(),
                                canonicalMessage.organizationId().value(),
                                canonicalMessage.runId().value(),
                                canonicalMessage.fromAgentInstanceId().value(),
                                canonicalMessage.sequence()));
            }

            @Override
            public boolean retireAfterCanonicalTermination(String agentId) {
                return registry.retireAfterCanonicalTermination(agentId);
            }
        };
    }

    /** Injectable transport used by deterministic boundary tests. */
    public CanonicalTeamRegistryMessageGateway(LegacyDispatcher dispatcher) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "legacy dispatcher must not be null");
    }

    /**
     * Projects an already accepted canonical message into the old mailbox
     * route.  Duplicate/rejected canonical outcomes never create a second
     * legacy delivery.
     */
    public DeliveryResult deliverAccepted(AgentMessageEnvelope message,
                                           AgentMessageService.SendResult canonicalResult) {
        if (message == null || canonicalResult == null) {
            return DeliveryResult.rejected(null, "CANONICAL_CONTEXT_MISSING");
        }
        if (canonicalResult.messageId() == null
                || !message.messageId().equals(canonicalResult.messageId())) {
            return DeliveryResult.rejected(message.messageId(), "CANONICAL_MESSAGE_ID_MISMATCH");
        }
        if (canonicalResult.outcome() != AgentMessageService.Outcome.SENT) {
            return DeliveryResult.rejected(message.messageId(), "CANONICAL_MESSAGE_NOT_ACCEPTED");
        }
        if (message.toAgentInstanceId() == null) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_ROLE_TARGET_NOT_PROJECTABLE");
        }

        String receiverId = message.toAgentInstanceId().value();
        return deliverAcceptedPayload(message, canonicalResult, receiverId,
                AgentMessageCodec.encode(message));
    }

    /**
     * Compatibility projection for the legacy DAG actor.  The canonical
     * envelope remains the authority; the supplied payload is only the
     * in-process completion bridge needed by the old WorkflowEngine and is
     * never accepted before the canonical result is SENT.
     */
    public DeliveryResult deliverAcceptedTask(AgentMessageEnvelope message,
                                              AgentMessageService.SendResult canonicalResult,
                                              String legacyReceiverId,
                                              Object legacyPayload) {
        if (message == null || message.messageType() != AgentMessageType.TASK_HANDOFF) {
            return DeliveryResult.rejected(message == null ? null : message.messageId(),
                    "LEGACY_TASK_TYPE_REQUIRED");
        }
        if (legacyReceiverId == null || legacyReceiverId.isBlank()
                || !legacyReceiverId.equals(legacyReceiverId.trim())) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_TARGET_ID_REQUIRED");
        }
        if (message.toAgentInstanceId() == null
                || !legacyReceiverId.equals(message.toAgentInstanceId().value())) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_TARGET_IDENTITY_MISMATCH");
        }
        if (legacyPayload == null) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_TASK_PAYLOAD_REQUIRED");
        }
        return deliverAcceptedPayload(message, canonicalResult, legacyReceiverId, legacyPayload);
    }

    /**
     * Projects the canonical POISON_PILL control to the old actor mailbox and
     * retires the registry entry without asking TeamRegistry to emit another
     * POISON_PILL.  A duplicate canonical result is allowed only for the
     * sender's durable projection-recovery boundary.
     */
    public DeliveryResult deliverAcceptedPoisonPill(AgentMessageEnvelope message,
                                                    AgentMessageService.SendResult canonicalResult,
                                                    String legacyReceiverId) {
        if (message == null || message.messageType() != AgentMessageType.CONTROL
                || !(message.payload() instanceof ControlPayload control)
                || !ControlPayload.POISON_PILL.equals(control.command())) {
            return DeliveryResult.rejected(message == null ? null : message.messageId(),
                    "LEGACY_POISON_PILL_CONTROL_REQUIRED");
        }
        if (legacyReceiverId == null || legacyReceiverId.isBlank()
                || !legacyReceiverId.equals(legacyReceiverId.trim())) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_TARGET_ID_REQUIRED");
        }
        if (message.toAgentInstanceId() == null
                || !legacyReceiverId.equals(message.toAgentInstanceId().value())) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_TARGET_IDENTITY_MISMATCH");
        }
        if (canonicalResult == null || canonicalResult.messageId() == null
                || !message.messageId().equals(canonicalResult.messageId())) {
            return DeliveryResult.rejected(message.messageId(), "CANONICAL_MESSAGE_ID_MISMATCH");
        }
        if (canonicalResult.outcome() != AgentMessageService.Outcome.SENT
                && canonicalResult.outcome() != AgentMessageService.Outcome.DUPLICATE) {
            return DeliveryResult.rejected(message.messageId(), "CANONICAL_MESSAGE_NOT_ACCEPTED");
        }

        AgentMessageService.SendResult projectionResult = canonicalResult.outcome()
                == AgentMessageService.Outcome.DUPLICATE
                ? new AgentMessageService.SendResult(AgentMessageService.Outcome.SENT,
                canonicalResult.messageId(), "MESSAGE_IDEMPOTENT") : canonicalResult;
        DeliveryResult projected = deliverAcceptedPayload(message, projectionResult,
                legacyReceiverId, null, MailMessage.MessageType.POISON_PILL,
                MailMessage.Priority.SYSTEM_CRITICAL);
        if (projected.status() != DeliveryStatus.ACCEPTED) return projected;
        if (!dispatcher.retireAfterCanonicalTermination(legacyReceiverId)) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_RETIRE_FAILED");
        }
        return new DeliveryResult(DeliveryStatus.ACCEPTED, message.messageId(),
                legacyReceiverId, "LEGACY_POISON_PILL_DELIVERED");
    }

    private DeliveryResult deliverAcceptedPayload(AgentMessageEnvelope message,
                                                  AgentMessageService.SendResult canonicalResult,
                                                  String receiverId,
                                                  Object payload) {
        return deliverAcceptedPayload(message, canonicalResult, receiverId, payload, null, null);
    }

    private DeliveryResult deliverAcceptedPayload(AgentMessageEnvelope message,
                                                  AgentMessageService.SendResult canonicalResult,
                                                  String receiverId,
                                                  Object payload,
                                                  MailMessage.MessageType overrideType,
                                                  MailMessage.Priority overridePriority) {
        if (message == null || canonicalResult == null) {
            return DeliveryResult.rejected(message == null ? null : message.messageId(),
                    "CANONICAL_CONTEXT_MISSING");
        }
        if (canonicalResult.messageId() == null
                || !message.messageId().equals(canonicalResult.messageId())) {
            return DeliveryResult.rejected(message.messageId(), "CANONICAL_MESSAGE_ID_MISMATCH");
        }
        if (canonicalResult.outcome() != AgentMessageService.Outcome.SENT) {
            return DeliveryResult.rejected(message.messageId(), "CANONICAL_MESSAGE_NOT_ACCEPTED");
        }
        if (receiverId == null || receiverId.isBlank()) {
            return DeliveryResult.rejected(message.messageId(), "LEGACY_TARGET_ID_REQUIRED");
        }
        MailMessage.MessageType type = overrideType == null
                ? legacyType(message.messageType()) : overrideType;
        MailMessage.Priority messagePriority = overridePriority == null
                ? priority(message.messageType()) : overridePriority;
        MailMessage legacy = new MailMessage(
                message.fromAgentInstanceId().value(), receiverId,
                type, payload, messagePriority);
        boolean online = dispatcher.isOnline(receiverId);
        if (!dispatcher.dispatchAccepted(legacy, message)) {
            return DeliveryResult.rejected(message.messageId(),
                    "LEGACY_DISPATCH_CONTEXT_REJECTED");
        }
        return new DeliveryResult(DeliveryStatus.ACCEPTED,
                message.messageId(),
                receiverId,
                online ? "LEGACY_DELIVERED" : "LEGACY_QUEUED_OFFLINE");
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

    @FunctionalInterface
    public interface LegacyDispatcher {
        boolean isOnline(String agentId);

        default void dispatch(MailMessage message) {
            throw new UnsupportedOperationException("legacy dispatcher must implement dispatch");
        }

        /**
         * Accepts a delivery only while the canonical envelope is available.
         * The default keeps injectable legacy test transports source-compatible;
         * the production TeamRegistry transport overrides this boundary.
         */
        default boolean dispatchAccepted(MailMessage message,
                                          AgentMessageEnvelope canonicalMessage) {
            dispatch(message);
            return true;
        }

        /** Removes a canonically terminated actor without emitting a second signal. */
        default boolean retireAfterCanonicalTermination(String agentId) {
            return false;
        }
    }

    public enum DeliveryStatus { ACCEPTED, REJECTED }

    public record DeliveryResult(DeliveryStatus status,
                                 StableId messageId,
                                 String receiverId,
                                 String reasonCode) {
        public DeliveryResult {
            status = Objects.requireNonNull(status, "delivery status must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "delivery reason must not be null");
            if (status == DeliveryStatus.ACCEPTED
                    && (messageId == null || receiverId == null || receiverId.isBlank())) {
                throw new IllegalArgumentException("accepted delivery needs message and receiver ids");
            }
        }

        static DeliveryResult rejected(StableId messageId, String reasonCode) {
            return new DeliveryResult(DeliveryStatus.REJECTED, messageId, null, reasonCode);
        }
    }
}
