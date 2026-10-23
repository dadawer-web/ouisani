package com.ouisani.aios.core.a2a;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the exact A2A/EventBus compatibility boundary from regressing. */
class A2aFederationEventPublisherArchitectureTest {

    @Test
    void legacyAdapterOwnsEventBusAndFederationDoesNot() throws Exception {
        String federation = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java"),
                StandardCharsets.UTF_8);
        String adapter = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/LegacyA2aEventBusPublisher.java"),
                StandardCharsets.UTF_8);

        assertFalse(federation.contains("import com.ouisani.aios.core.network.EventBus"));
        assertFalse(federation.contains("EventBus.instance()"));
        assertTrue(adapter.contains("EventBus.instance()"));
        assertTrue(federation.contains("new LegacyA2aEventBusPublisher()"));
    }
}
