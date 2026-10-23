package com.ouisani.aios.core.llm;

/** Provider circuit state machine. */
public enum ProviderCircuitState {
    CLOSED,
    OPEN,
    HALF_OPEN
}
