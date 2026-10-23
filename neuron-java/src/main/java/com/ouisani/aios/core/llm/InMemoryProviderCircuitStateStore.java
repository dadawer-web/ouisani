package com.ouisani.aios.core.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Deterministic offline store used by unit/Fake Provider tests. */
public final class InMemoryProviderCircuitStateStore implements ProviderCircuitStateStore {
    private final ConcurrentHashMap<ProviderCircuitKey, ProviderCircuitSnapshot> values =
            new ConcurrentHashMap<>();

    @Override
    public Optional<ProviderCircuitSnapshot> load(ProviderCircuitKey key) {
        return Optional.ofNullable(values.get(key));
    }

    @Override
    public List<ProviderCircuitSnapshot> loadAll() {
        return List.copyOf(new ArrayList<>(values.values()));
    }

    @Override
    public void save(ProviderCircuitSnapshot snapshot) {
        values.put(snapshot.key(), snapshot);
    }

    @Override
    public void clear() {
        values.clear();
    }
}
