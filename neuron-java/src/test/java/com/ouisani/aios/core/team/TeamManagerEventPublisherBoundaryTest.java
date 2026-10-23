package com.ouisani.aios.core.team;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves TeamManager uses the injected event boundary and no longer owns a
 * direct legacy EventBus call.  The captured publisher is a test double only;
 * the default production adapter still preserves the old channel semantics.
 */
class TeamManagerEventPublisherBoundaryTest {

    @Test
    void teamMutationUsesInjectedPublisher() {
        List<String> channels = new ArrayList<>();
        List<String> payloads = new ArrayList<>();
        TeamManager manager = TeamManager.forTesting((channel, payload) -> {
            channels.add(channel);
            payloads.add(payload);
        });

        String teamName = "event-boundary-" + System.nanoTime();
        manager.createTeam(new TeamManager.TeamSpec(
                teamName, "creator", List.of(), "event boundary"));
        manager.createTask(teamName, "creator", "record task", "unassigned");

        assertEquals(List.of("sys.telemetry.events", "sys.telemetry.events"), channels);
        assertTrue(payloads.get(0).contains("TEAM_CREATED"));
        assertTrue(payloads.get(1).contains("TASK_CREATED"));
    }

    @Test
    void managerSourceHasNoDirectLegacyEventBusDependency() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/TeamManager.java"),
                StandardCharsets.UTF_8);

        assertFalse(source.contains("import com.ouisani.aios.core.network.EventBus"));
        assertFalse(source.contains("EventBus.instance()"));
        assertTrue(source.contains("TeamEventPublisher"));
        assertTrue(source.contains("eventPublisher.publish"));
    }
}
