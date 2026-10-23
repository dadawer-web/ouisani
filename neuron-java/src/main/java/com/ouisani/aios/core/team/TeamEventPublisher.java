package com.ouisani.aios.core.team;

/**
 * Small composition boundary for TeamManager compatibility events.
 *
 * <p>The team domain does not own the legacy EventBus.  The application
 * composition may inject a durable/typed publisher; the default composition
 * uses the explicit legacy adapter only while old consumers are still
 * present.</p>
 */
@FunctionalInterface
public interface TeamEventPublisher {

    /** Publishes an already-rendered compatibility event to its channel. */
    void publish(String channel, String payload);
}
