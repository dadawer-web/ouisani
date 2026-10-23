package com.ouisani.aios.core.llm;

import java.util.Optional;

/**
 * Short-lived propagation seam for synchronous provider calls.  Durable
 * identity remains in {@link ProviderCallContext}; this holder is only a
 * correlation bridge for an adapter worker and is always restored on close.
 */
public final class LlmCallContext {
    private static final ThreadLocal<ProviderCallContext> CURRENT = new ThreadLocal<>();

    private LlmCallContext() {
    }

    public static Optional<ProviderCallContext> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static Scope open(ProviderCallContext context) {
        ProviderCallContext previous = CURRENT.get();
        if (context == null) CURRENT.remove();
        else CURRENT.set(context);
        return new Scope(previous);
    }

    public static final class Scope implements AutoCloseable {
        private final ProviderCallContext previous;
        private boolean closed;

        private Scope(ProviderCallContext previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }
}
