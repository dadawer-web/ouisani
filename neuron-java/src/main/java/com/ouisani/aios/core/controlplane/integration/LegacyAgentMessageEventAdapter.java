package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.network.EventBus;

import java.util.Objects;

/** Converts the structured message DTO to the existing EventBus channel. */
public final class LegacyAgentMessageEventAdapter implements AgentMessagePublisher {

    public static final String CHANNEL = "sys.controlplane.agent_messages";

    private final EventBus eventBus;

    public LegacyAgentMessageEventAdapter(EventBus eventBus) {
        this.eventBus = Objects.requireNonNull(eventBus, "event bus must not be null");
    }

    @Override
    public String adapterSource() {
        return "legacy_event_bus_adapter";
    }

    @Override
    public PublishResult publish(AgentMessageEnvelope message) {
        if (message == null) return new PublishResult(Outcome.REJECTED, null, "MESSAGE_MISSING");
        try {
            eventBus.broadcast(CHANNEL, serialize(message));
            return new PublishResult(Outcome.PUBLISHED, message.messageId(), "MESSAGE_PUBLISHED");
        } catch (RuntimeException failure) {
            return new PublishResult(Outcome.REJECTED, message.messageId(), "MESSAGE_PUBLISH_FAILED");
        }
    }

    public String serialize(AgentMessageEnvelope message) {
        return AgentMessageCodec.encode(Objects.requireNonNull(message));
    }

    public AgentMessageEnvelope deserialize(String value) {
        return AgentMessageCodec.decode(value);
    }
}
