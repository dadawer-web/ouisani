package com.ouisani.aios.core.controlplane.domain.memory;

/** Vector/search index boundary kept separate from metadata and body storage. */
public interface MemoryIndexProvider {

    String providerName();

    /** Upsert only the metadata/reference needed by the index. */
    void upsert(MemoryRecord record);

    /** Remove one record from the index; failure is intentionally observable. */
    void remove(MemoryRecord record);
}
