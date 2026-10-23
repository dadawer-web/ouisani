package com.ouisani.aios.core.controlplane.domain.message;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Domain port for message delivery; EventBus adapters live outside Domain. */
@FunctionalInterface
public interface AgentMessagePublisher {

    PublishResult publish(AgentMessageEnvelope message);

    /** Stable adapter provenance for audit; not a Java class name or payload field. */
    default String adapterSource() {
        return "agent_message_publisher";
    }

    enum Outcome {
        PUBLISHED,
        DUPLICATE,
        REJECTED
    }

    record PublishResult(Outcome outcome, StableId messageId, String reason) {
        public PublishResult {
            outcome = Objects.requireNonNull(outcome, "message publish outcome must not be null");
            if (outcome != Outcome.REJECTED && messageId == null) {
                throw new NullPointerException("published message id must not be null");
            }
            reason = reason == null ? "" : reason;
        }
    }
}
