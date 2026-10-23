package com.ouisani.aios.core.team;

import com.ouisani.aios.core.network.EventBus;

import java.util.Objects;

/**
 * Compatibility adapter for the pre-control-plane TeamManager event
 * channels.  It contains the only EventBus dependency for this boundary.
 */
final class LegacyTeamEventBusPublisher implements TeamEventPublisher {

    private final EventBus eventBus;

    LegacyTeamEventBusPublisher() {
        this(EventBus.instance());
    }

    LegacyTeamEventBusPublisher(EventBus eventBus) {
        this.eventBus = Objects.requireNonNull(eventBus, "event bus must not be null");
    }

    @Override
    public void publish(String channel, String payload) {
        eventBus.broadcast(channel, payload);
    }
}
