package com.ouisani.aios.core.llm;

import java.util.List;
import java.util.Optional;

/** Durable storage port for provider circuit snapshots. */
public interface ProviderCircuitStateStore {
    Optional<ProviderCircuitSnapshot> load(ProviderCircuitKey key);

    List<ProviderCircuitSnapshot> loadAll();

    void save(ProviderCircuitSnapshot snapshot);

    default void clear() {
        // Test stores may clear their in-memory state; durable stores may opt in.
    }
}
