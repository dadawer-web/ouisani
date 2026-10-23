package com.ouisani.aios.core.controlplane.domain.runtime;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Durable lifecycle for a Run-scoped AgentInstance.
 *
 * <p>An instance is never silently reused after it becomes interrupted,
 * orphaned or terminal.  A retry/reassignment creates a new instance.</p>
 */
public enum AgentInstanceLifecycleState {
    CREATED,
    RUNNING,
    FAILED_SAFE_TO_RETRY,
    FAILED,
    BLOCKED,
    INTERRUPTED,
    CANCELLED,
    SUCCEEDED,
    IN_DOUBT,
    ORPHANED;

    private Set<AgentInstanceLifecycleState> transitions;

    static {
        // A deterministic/synchronous adapter may return a result before a
        // separate started event is emitted.  The result event is still the
        // durable proof of the transition; it must not be synthesized by the
        // repository.
        CREATED.transitions = states(RUNNING, SUCCEEDED, FAILED_SAFE_TO_RETRY, FAILED,
                BLOCKED, INTERRUPTED, CANCELLED, IN_DOUBT, ORPHANED);
        RUNNING.transitions = states(SUCCEEDED, FAILED_SAFE_TO_RETRY, FAILED, BLOCKED,
                INTERRUPTED, CANCELLED, IN_DOUBT, ORPHANED);
        FAILED_SAFE_TO_RETRY.transitions = states(ORPHANED, CANCELLED);
        FAILED.transitions = Set.of();
        BLOCKED.transitions = states(ORPHANED, CANCELLED);
        INTERRUPTED.transitions = states(ORPHANED, CANCELLED);
        CANCELLED.transitions = Set.of();
        SUCCEEDED.transitions = Set.of();
        IN_DOUBT.transitions = Set.of();
        ORPHANED.transitions = Set.of();
    }

    public boolean canTransitionTo(AgentInstanceLifecycleState target) {
        Objects.requireNonNull(target, "agent instance target state must not be null");
        return this == target || transitions.contains(target);
    }

    public boolean terminal() {
        return this == FAILED || this == CANCELLED || this == SUCCEEDED
                || this == IN_DOUBT || this == ORPHANED;
    }

    public boolean executable() {
        return this == CREATED || this == RUNNING;
    }

    private static Set<AgentInstanceLifecycleState> states(AgentInstanceLifecycleState... values) {
        EnumSet<AgentInstanceLifecycleState> result = EnumSet.noneOf(AgentInstanceLifecycleState.class);
        for (AgentInstanceLifecycleState value : values) result.add(value);
        return Set.copyOf(result);
    }
}
