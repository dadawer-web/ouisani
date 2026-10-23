package com.ouisani.aios.user.bin;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the EventBus compatibility dependency outside the app orchestrator. */
class AiosAppManagerOutputPublisherArchitectureTest {

    @Test
    void globalEventBusIsConfinedToTheExplicitProjectionAdapter() throws Exception {
        String manager = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java"),
                StandardCharsets.UTF_8);
        String adapter = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/bin/LegacyAppOutputEventBusPublisher.java"),
                StandardCharsets.UTF_8);

        assertFalse(manager.contains("EventBus.instance().broadcast"));
        assertTrue(adapter.contains("EventBus.instance()"));
        assertTrue(adapter.contains("eventBus.broadcast(channel, payload)"));
    }
}
