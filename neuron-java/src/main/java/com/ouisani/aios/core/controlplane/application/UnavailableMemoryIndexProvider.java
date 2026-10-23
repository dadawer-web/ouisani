package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.memory.MemoryIndexProvider;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;

/**
 * Explicit fail-closed default until a real vector/index connector is
 * mounted.  Metadata remains durable, but index state is FAILED rather than
 * being reported as searchable or deleted.
 */
public final class UnavailableMemoryIndexProvider implements MemoryIndexProvider {

    @Override
    public String providerName() {
        return "index-not-mounted";
    }

    @Override
    public void upsert(MemoryRecord record) {
        throw new IllegalStateException("memory index provider is not mounted");
    }

    @Override
    public void remove(MemoryRecord record) {
        throw new IllegalStateException("memory index provider is not mounted");
    }
}
