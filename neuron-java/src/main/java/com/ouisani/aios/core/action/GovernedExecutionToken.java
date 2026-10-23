package com.ouisani.aios.core.action;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opaque marker installed only after {@link ActionGate} authorization (and,
 * when configured, the durable Action Ledger claim) has succeeded.
 *
 * <p>The token is deliberately not constructible by callers. It is a narrow
 * hand-off from the governed facade to a leaf that must refuse direct
 * invocation, such as a Process/MCP/remote tool. The ActionEnvelope remains
 * the authorization fact; this marker is only a leaf-boundary assertion.</p>
 */
public final class GovernedExecutionToken {

    private final String actionId;
    private final String actionDigest;
    private final AtomicBoolean consumed = new AtomicBoolean();

    private GovernedExecutionToken(String actionId, String actionDigest) {
        this.actionId = Objects.requireNonNull(actionId, "actionId");
        this.actionDigest = Objects.requireNonNull(actionDigest, "actionDigest");
    }

    static GovernedExecutionToken issue(ActionEnvelope envelope) {
        Objects.requireNonNull(envelope, "envelope");
        return new GovernedExecutionToken(envelope.actionId(), envelope.actionDigest());
    }

    /** Returns whether this marker was issued for the supplied action facts. */
    public boolean matches(ActionEnvelope envelope) {
        return envelope != null
                && actionId.equals(envelope.actionId())
                && actionDigest.equals(envelope.actionDigest());
    }

    /**
     * Consume the marker once at a leaf that requires a governed invocation.
     * Reusing a captured token for a second direct call is rejected.
     */
    public boolean consume() {
        return consumed.compareAndSet(false, true);
    }
}
