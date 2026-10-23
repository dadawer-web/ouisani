package com.ouisani.aios.user.apps.omnifactory;

import com.ouisani.aios.core.network.EventBus;

/** Explicit source-compatible projection for legacy workflow channels. */
final class LegacyWorkflowEventBusPublisher implements WorkflowEventPublisher {

    private final EventBus eventBus;

    LegacyWorkflowEventBusPublisher() {
        this(EventBus.instance());
    }

    LegacyWorkflowEventBusPublisher(EventBus eventBus) {
        this.eventBus = java.util.Objects.requireNonNull(eventBus, "eventBus must not be null");
    }

    @Override
    public void publish(String channel, String payload) {
        eventBus.broadcast(channel, payload);
    }
}
