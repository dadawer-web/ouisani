package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryRecord;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryScope;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryStatus;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Proves that the local index is a durable metadata projection, not a body store. */
class SqliteMemoryIndexProviderTest {

    private static final Instant NOW = Instant.parse("2026-09-07T08:00:00Z");
    private static final StableId ORG = new StableId("org-index");

    @TempDir
    Path temp;

    @Test
    void projectionSurvivesProviderRecreationAndStoresReferencesOnly() throws Exception {
        Path databasePath = temp.resolve("memory-index.sqlite");
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(databasePath));
        MemoryRecord record = new MemoryRecord(
                new StableId("memory-index"), 1L, ORG, MemoryScope.PRIVATE,
                new StableId("agent-index"), null,
                List.of(new StableId("artifact-source-index")),
                "resource://space-index/memory/1.txt", "bounded summary", "chat",
                new StableId("agent-index"), NOW, null, MemoryStatus.CANDIDATE, null, 0.75);

        MemoryMetadataRepository metadata = new MemoryMetadataRepository(database,
                "test-content", "sqlite-memory-index");
        metadata.insert(record, null, null, null);
        SqliteMemoryIndexProvider provider = new SqliteMemoryIndexProvider(database,
                Clock.fixed(NOW, ZoneOffset.UTC));
        provider.upsert(record);

        assertEquals(1L, provider.count(ORG));

        SqliteMemoryIndexProvider restarted = new SqliteMemoryIndexProvider(database,
                Clock.fixed(NOW.plusSeconds(1), ZoneOffset.UTC));
        assertEquals(1L, restarted.count(ORG));
        assertEquals(0L, restarted.count(new StableId("org-other")));

        try (Connection connection = database.open()) {
            try (var columns = connection.createStatement().executeQuery(
                    "PRAGMA table_info(memory_index_facts)")) {
                boolean hasBodyColumn = false;
                while (columns.next()) {
                    String name = columns.getString("name");
                    hasBodyColumn |= name.equalsIgnoreCase("content")
                            || name.equalsIgnoreCase("content_body")
                            || name.equalsIgnoreCase("vector");
                }
                assertFalse(hasBodyColumn, "the control-plane index must not store body/vector data");
            }
        }

        restarted.remove(record);
        assertEquals(0L, restarted.count(ORG));
        assertTrue(java.nio.file.Files.exists(databasePath));
    }
}
