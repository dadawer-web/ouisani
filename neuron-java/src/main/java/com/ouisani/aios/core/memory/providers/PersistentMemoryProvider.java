package com.ouisani.aios.core.memory.providers;

import java.util.List;
import java.util.Map;

/**
 * Optional persistence capabilities consumed by {@code VersionedMemoryStore}.
 * Implementations expose every stored version so the in-memory index can be
 * rebuilt after a process restart without coupling the lifecycle layer to a
 * particular database.
 */
public interface PersistentMemoryProvider extends MemoryProvider {

    /** All non-deleted, keyed records grouped by agent id. */
    Map<String, List<MemoryRecord>> loadAllRecords();

    /** Permanently remove every version of one logical key. */
    boolean deleteKey(String agentId, String key);

    /** Number of current logical records across all agents. */
    long currentRecordCount();

    /** Wall-clock time of the most recent successful mutation, or zero. */
    long lastWriteAt();

    /** SUCCESS, FAILED, or NEVER for the most recent mutation attempt. */
    String lastWriteStatus();

    /** Diagnostic for the latest failed mutation, otherwise null. */
    String lastWriteError();

    /** Human-readable database location for diagnostics. */
    String storageLocation();
}
