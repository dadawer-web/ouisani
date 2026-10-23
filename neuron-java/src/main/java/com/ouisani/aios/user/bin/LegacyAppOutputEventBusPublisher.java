package com.ouisani.aios.user.bin;

import com.ouisani.aios.core.network.EventBus;

/** Explicit source-compatible projection for the legacy app output channel. */
final class LegacyAppOutputEventBusPublisher implements AppOutputEventPublisher {

    private final EventBus eventBus;

    LegacyAppOutputEventBusPublisher() {
        this(EventBus.instance());
    }

    LegacyAppOutputEventBusPublisher(EventBus eventBus) {
        this.eventBus = java.util.Objects.requireNonNull(eventBus, "eventBus must not be null");
    }

    @Override
    public void publish(String channel, String payload) {
        eventBus.broadcast(channel, payload);
    }
}
