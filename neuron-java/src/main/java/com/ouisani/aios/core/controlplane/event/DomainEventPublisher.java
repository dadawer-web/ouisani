package com.ouisani.aios.core.controlplane.event;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.Objects;

/** Port owned by the Domain; transport and legacy buses implement it outside. */
@FunctionalInterface
public interface DomainEventPublisher {

    PublishResult publish(ControlPlaneEvent event);

    enum Outcome {
        PUBLISHED,
        DUPLICATE,
        REJECTED
    }

    record PublishResult(Outcome outcome, StableId eventId, String reason) {
        public PublishResult {
            outcome = Objects.requireNonNull(outcome, "publish outcome must not be null");
            if (outcome != Outcome.REJECTED && eventId == null) {
                throw new NullPointerException("published event id must not be null");
            }
            reason = reason == null ? "" : reason;
        }

        public boolean accepted() {
            return outcome == Outcome.PUBLISHED || outcome == Outcome.DUPLICATE;
        }
    }
}
