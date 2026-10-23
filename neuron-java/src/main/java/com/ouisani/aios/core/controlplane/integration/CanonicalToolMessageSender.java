package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.tool.ToolMessageContext;

import java.util.Objects;
import java.util.function.Function;

/**
 * Production composition for SendMessageTool: persist/authorize first, then
 * perform the one-way TeamRegistry compatibility projection.
 */
public final class CanonicalToolMessageSender implements ToolMessageContext.StructuredMessageSender {

    private final Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter;
    private final CanonicalTeamRegistryMessageGateway legacyGateway;

    public CanonicalToolMessageSender(AgentMessageService service,
                                      CanonicalTeamRegistryMessageGateway legacyGateway) {
        this(Objects.requireNonNull(service, "agent message service must not be null")::send,
                legacyGateway);
    }

    /** Injectable writer overload keeps the side-effect leaf behind an explicit application port. */
    public CanonicalToolMessageSender(
            Function<AgentMessageEnvelope, AgentMessageService.SendResult> canonicalWriter,
            CanonicalTeamRegistryMessageGateway legacyGateway) {
        this.canonicalWriter = Objects.requireNonNull(canonicalWriter,
                "canonical message writer must not be null");
        this.legacyGateway = Objects.requireNonNull(legacyGateway,
                "canonical TeamRegistry gateway must not be null");
    }

    @Override
    public ToolMessageContext.SendResult send(AgentMessageEnvelope message) {
        AgentMessageService.SendResult persisted = canonicalWriter.apply(message);
        if (persisted.outcome() == AgentMessageService.Outcome.DUPLICATE) {
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.DUPLICATE,
                    persisted.reasonCode());
        }
        if (persisted.outcome() != AgentMessageService.Outcome.SENT) {
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.REJECTED,
                    persisted.reasonCode());
        }
        CanonicalTeamRegistryMessageGateway.DeliveryResult projection =
                legacyGateway.deliverAccepted(message, persisted);
        if (projection.status() != CanonicalTeamRegistryMessageGateway.DeliveryStatus.ACCEPTED) {
            return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.DELIVERY_FAILED,
                    "LEGACY_PROJECTION_GAP");
        }
        return new ToolMessageContext.SendResult(ToolMessageContext.Outcome.SENT,
                "MESSAGE_PUBLISHED");
    }
}
