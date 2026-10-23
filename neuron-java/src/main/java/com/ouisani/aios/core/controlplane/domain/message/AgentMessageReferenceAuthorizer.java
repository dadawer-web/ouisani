package com.ouisani.aios.core.controlplane.domain.message;

import java.util.Objects;

/** Port used by the application layer to authorize referenced Artifact/Memory metadata. */
@FunctionalInterface
public interface AgentMessageReferenceAuthorizer {

    Decision authorize(AgentMessageEnvelope message);

    record Decision(Outcome outcome, String reasonCode) {
        public Decision {
            outcome = Objects.requireNonNull(outcome, "reference decision outcome must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "reference decision code must not be null");
        }

        public boolean allowed() {
            return outcome == Outcome.ALLOWED;
        }
    }

    enum Outcome { ALLOWED, DENIED }
}
