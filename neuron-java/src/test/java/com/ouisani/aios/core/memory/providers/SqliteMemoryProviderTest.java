package com.ouisani.aios.core.memory.providers;

import com.ouisani.aios.core.memory.MemoryLayer;
import com.ouisani.aios.core.memory.VersionedMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SqliteMemoryProviderTest {

    @TempDir
    Path tempDir;

    @Test
    void recordsVersionsAndMetadataSurviveReopen() {
        Path database = tempDir.resolve("memory.sqlite3");
        SqliteMemoryProvider firstProvider = new SqliteMemoryProvider(database);
        VersionedMemoryStore firstStore = new VersionedMemoryStore(firstProvider);

        assertTrue(firstStore.store("chat", record("preference", "likes concise answers", 100L)));
        assertTrue(firstStore.store("chat", record("preference", "likes concise Chinese answers", 200L)));
        assertEquals(2L, firstStore.current("chat", "preference").version());
        assertEquals(1, firstStore.history("chat", "preference").size());
        assertTrue(firstStore.status().persistent());
        assertEquals("SQLite", firstStore.status().provider());
        assertEquals(1L, firstStore.status().totalRecordCount());
        assertTrue(firstStore.status().lastWriteAt() > 0L);
        assertEquals("SUCCESS", firstStore.status().lastWriteStatus());
        assertNull(firstStore.status().lastWriteError());

        SqliteMemoryProvider reopenedProvider = new SqliteMemoryProvider(database);
        VersionedMemoryStore reopenedStore = new VersionedMemoryStore(reopenedProvider);
        assertEquals("likes concise Chinese answers",
                reopenedStore.current("chat", "preference").content());
        assertEquals(2L, reopenedStore.current("chat", "preference").version());
        assertEquals("likes concise answers",
                reopenedStore.history("chat", "preference").getFirst().content());
    }

    @Test
    void deletionSurvivesReopen() {
        Path database = tempDir.resolve("delete.sqlite3");
        VersionedMemoryStore firstStore = new VersionedMemoryStore(new SqliteMemoryProvider(database));
        assertTrue(firstStore.store("chat", record("obsolete", "remove me", 100L)));
        assertTrue(firstStore.delete("chat", "obsolete"));

        VersionedMemoryStore reopened = new VersionedMemoryStore(new SqliteMemoryProvider(database));
        assertNull(reopened.current("chat", "obsolete"));
        assertEquals(0L, reopened.status().totalRecordCount());
    }

    private static MemoryRecord record(String key, String content, long timestamp) {
        return new MemoryRecord(key, content, "test", timestamp, 0.9,
                MemoryDomain.USER, MemoryLayer.L1, 1L);
    }
}
