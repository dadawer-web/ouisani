package com.ouisani.aios.core.team;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the TeamManager/EventBus compatibility boundary explicit and exact. */
class TeamManagerEventPublisherArchitectureTest {

    @Test
    void legacyAdapterOwnsEventBusAndTeamManagerDoesNot() throws Exception {
        String manager = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/TeamManager.java"),
                StandardCharsets.UTF_8);
        String adapter = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/LegacyTeamEventBusPublisher.java"),
                StandardCharsets.UTF_8);

        assertFalse(manager.contains("import com.ouisani.aios.core.network.EventBus"));
        assertFalse(manager.contains("EventBus.instance()"));
        assertTrue(adapter.contains("EventBus.instance()"));
        assertTrue(manager.contains("new LegacyTeamEventBusPublisher()"));
    }
}
