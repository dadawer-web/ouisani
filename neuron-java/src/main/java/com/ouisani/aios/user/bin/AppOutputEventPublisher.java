package com.ouisani.aios.user.bin;

/**
 * Narrow event projection boundary for legacy application stdout.
 *
 * <p>The application runner does not depend on the global EventBus.  The
 * default composition can keep the old channel through an explicit adapter;
 * the control-plane composition may inject a durable/event-envelope
 * publisher without changing the runner.</p>
 */
@FunctionalInterface
public interface AppOutputEventPublisher {

    void publish(String channel, String payload);
}
