package com.ouisani.aios.core.a2a;

/**
 * Composition boundary for A2A compatibility notifications.
 *
 * <p>A2aFederation does not own the legacy EventBus.  The default local
 * composition may install the compatibility adapter while typed durable
 * control-plane events are introduced.</p>
 */
@FunctionalInterface
public interface A2aEventPublisher {

    /** Publishes a bounded compatibility payload to the named channel. */
    void publish(String channel, String payload);
}
