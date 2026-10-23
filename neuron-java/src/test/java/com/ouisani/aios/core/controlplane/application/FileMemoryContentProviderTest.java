package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileMemoryContentProviderTest {

    @TempDir
    Path tempDir;

    @Test
    void storesReadsAndRetainsDigestBoundContentOutsideSqlite() {
        FileMemoryContentProvider provider = new FileMemoryContentProvider(tempDir.resolve("memory-content"));
        String reference = provider.storeText(new StableId("org-memory"),
                new StableId("memory-one"), "durable local memory");

        assertEquals("durable local memory", provider.readText(reference));
        provider.retain(reference);
        assertTrue(reference.startsWith("memory-file:v1/"));
        assertTrue(Files.exists(tempDir.resolve("memory-content")));
    }

    @Test
    void detectsTamperingAndRejectsPathTraversal() throws Exception {
        Path root = tempDir.resolve("memory-content");
        FileMemoryContentProvider provider = new FileMemoryContentProvider(root);
        String reference = provider.storeText(new StableId("org-memory"),
                new StableId("memory-two"), "original");
        String relative = reference.substring("memory-file:v1/".length());
        Files.write(root.resolve(relative), "tampered".getBytes(StandardCharsets.UTF_8));

        assertThrows(IllegalStateException.class, () -> provider.retain(reference));
        assertThrows(IllegalArgumentException.class,
                () -> provider.readText("memory-file:v1/../outside/" + "0".repeat(64)));
    }

    @Test
    void tombstoneRetainsBodyInRetentionAreaAndReadFailsClosed() {
        Path root = tempDir.resolve("memory-content");
        FileMemoryContentProvider provider = new FileMemoryContentProvider(root);
        String reference = provider.storeText(new StableId("org-memory"),
                new StableId("memory-three"), "retained body");

        provider.tombstone(reference);

        assertThrows(IllegalStateException.class, () -> provider.readText(reference));
        try {
            assertTrue(Files.isDirectory(root.resolve(".tombstones")));
            try (var entries = Files.list(root.resolve(".tombstones"))) {
                assertTrue(entries.findAny().isPresent());
            }
        } catch (Exception failure) {
            throw new AssertionError("tombstone retention area was not created", failure);
        }
    }
}
