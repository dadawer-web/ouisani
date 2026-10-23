package com.ouisani.aios.core.team;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The source-compatible TeamManager task API must not remain an assignment
 * mailbox bypass.  Canonical assignment coverage lives in TeamTool tests.
 */
class TeamManagerLegacyBoundaryTest {

    @Test
    void legacyAssignedTaskIsDeniedBeforeTaskOrMailboxMutation() {
        String teamName = unique("team-legacy-assignment");
        TeamManager manager = TeamManager.instance();
        manager.createTeam(new TeamManager.TeamSpec(
                teamName, "team-creator", List.of("team-target"), "legacy boundary"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.createTask(teamName, "team-creator", "must not assign", "team-target"));

        assertEquals("TEAM_TASK_CANONICAL_DELIVERY_REQUIRED", failure.getMessage());
        assertTrue(manager.getTeamState(teamName).tasks().isEmpty());
    }

    @Test
    void unassignedLegacyTaskRemainsSideEffectFree() {
        String teamName = unique("team-legacy-unassigned");
        TeamManager manager = TeamManager.instance();
        manager.createTeam(new TeamManager.TeamSpec(
                teamName, "team-creator", List.of(), "legacy unassigned boundary"));

        TeamManager.TeamTask task = manager.createTask(
                teamName, "team-creator", "record only", "unassigned");

        assertEquals("unassigned", task.assigneeId());
        assertEquals(1, manager.getTeamState(teamName).tasks().size());
    }

    @Test
    void legacyMessageEntryIsDeniedBeforeMailboxLookupOrMutation() {
        String teamName = unique("team-legacy-message");
        TeamManager manager = TeamManager.instance();
        manager.createTeam(new TeamManager.TeamSpec(
                teamName, "team-creator", List.of("team-target"), "legacy message boundary"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.sendMessage(teamName, "team-creator", "team-target", "must not deliver"));

        assertEquals("TEAM_MESSAGE_CANONICAL_DELIVERY_REQUIRED", failure.getMessage());
        assertEquals(2, manager.getTeamState(teamName).members().size());
        assertTrue(manager.getTeamState(teamName).tasks().isEmpty());
    }

    private static String unique(String prefix) {
        return prefix + "-" + System.nanoTime();
    }
}
