package com.ouisani.aios.core.controlplane.domain.message;

import java.util.Objects;

/** Port used by the application layer to validate a message's delegation chain. */
@FunctionalInterface
public interface AgentMessageDelegationAuthorizer {

    Decision authorize(AgentMessageEnvelope message);

    record Decision(Outcome outcome, String reasonCode) {
        public Decision {
            outcome = Objects.requireNonNull(outcome, "delegation decision outcome must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "delegation decision code must not be null");
        }

        public boolean allowed() {
            return outcome == Outcome.ALLOWED;
        }
    }

    enum Outcome { ALLOWED, DENIED }
}
