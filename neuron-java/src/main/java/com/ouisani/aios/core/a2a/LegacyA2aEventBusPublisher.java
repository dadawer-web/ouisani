package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.network.EventBus;

import java.util.Objects;

/** Compatibility adapter for the pre-control-plane A2A notification channels. */
final class LegacyA2aEventBusPublisher implements A2aEventPublisher {

    private final EventBus eventBus;

    LegacyA2aEventBusPublisher() {
        this(EventBus.instance());
    }

    LegacyA2aEventBusPublisher(EventBus eventBus) {
        this.eventBus = Objects.requireNonNull(eventBus, "event bus must not be null");
    }

    @Override
    public void publish(String channel, String payload) {
        eventBus.broadcast(channel, payload);
    }
}
