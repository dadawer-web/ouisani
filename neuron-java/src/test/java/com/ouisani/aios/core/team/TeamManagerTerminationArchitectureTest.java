package com.ouisani.aios.core.team;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Precise architecture fence for the migrated TeamManager delete sender.
 * This intentionally inspects only {@code deleteTeam}; shutdown request and
 * other legacy senders remain separate migration items.
 */
class TeamManagerTerminationArchitectureTest {

    @Test
    void legacyDeleteHasNoDirectMailboxOrRegistrySideEffect() throws IOException {
        String source = Files.readString(Path.of("src", "main", "java", "com", "ouisani",
                "aios", "core", "team", "TeamManager.java"), StandardCharsets.UTF_8);
        String legacyDelete = methodBody(source, "public void deleteTeam(");

        assertTrue(legacyDelete.contains("TEAM_DELETE_CANONICAL_CONTEXT_REQUIRED"));
        assertFalse(legacyDelete.contains("getMailbox"));
        assertFalse(legacyDelete.contains("TeamRegistry.getInstance()"));
        assertFalse(legacyDelete.contains("new MailMessage"));
    }

    @Test
    void canonicalDeleteRequiresExplicitMessageContextAndSender() throws IOException {
        String source = Files.readString(Path.of("src", "main", "java", "com", "ouisani",
                "aios", "core", "team", "TeamManager.java"), StandardCharsets.UTF_8);

        assertTrue(source.contains("deleteTeamWithCanonicalContext"));
        assertTrue(source.contains("installCanonicalTerminationSender"));
        assertTrue(source.contains("TEAM_DELETE_CANONICAL_SENDER_NOT_MOUNTED"));
        assertTrue(source.contains("TEAM_DELETE_CANONICAL_DELEGATION_REQUIRED"));
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "exact TeamManager delete signature must remain present");
        int opening = source.indexOf('{', start);
        assertTrue(opening >= 0, "delete method must have a body");
        int depth = 0;
        for (int index = opening; index < source.length(); index++) {
            char value = source.charAt(index);
            if (value == '{') depth++;
            if (value == '}' && --depth == 0) return source.substring(start, index + 1);
        }
        throw new AssertionError("delete method body is not balanced");
    }
}
