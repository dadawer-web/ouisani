package com.ouisani.aios.user.apps.omnifactory;

/**
 * Narrow compatibility event boundary for WorkflowEngine status events.
 *
 * <p>The engine owns event sequencing and payload construction, while the
 * host decides whether the event is projected to the legacy bus or to a
 * canonical event sink.  No execution or recovery authority is granted by
 * this interface.</p>
 */
@FunctionalInterface
public interface WorkflowEventPublisher {

    void publish(String channel, String payload);
}
