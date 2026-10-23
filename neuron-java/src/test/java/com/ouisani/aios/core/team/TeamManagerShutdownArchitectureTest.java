package com.ouisani.aios.core.team;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the exact legacy requestShutdown signature from regaining a mailbox
 * or TeamRegistry side effect.
 */
class TeamManagerShutdownArchitectureTest {

    @Test
    void legacyShutdownRequestIsDenyOnly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/TeamManager.java"),
                StandardCharsets.UTF_8);
        String body = methodBody(source, "public void requestShutdown(");

        assertTrue(body.contains("TEAM_SHUTDOWN_CANONICAL_CONTEXT_REQUIRED"));
        assertFalse(body.contains("getMailbox"));
        assertFalse(body.contains("TeamRegistry.getInstance()"));
        assertFalse(body.contains("new MailMessage"));
    }

    @Test
    void canonicalShutdownBoundaryIsMountedExplicitly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/TeamManager.java"),
                StandardCharsets.UTF_8);

        assertTrue(source.contains("requestShutdownWithCanonicalContext"));
        assertTrue(source.contains("installCanonicalShutdownRequestSender"));
        assertTrue(source.contains("approveShutdownWithCanonicalContext"));
        assertTrue(source.contains("installCanonicalShutdownApprovalSender"));
        assertTrue(source.contains("rejectShutdownWithCanonicalContext"));
        assertTrue(source.contains("installCanonicalShutdownRejectionSender"));
        assertTrue(source.contains("TEAM_SHUTDOWN_CANONICAL_SENDER_NOT_MOUNTED"));
        assertTrue(source.contains("TEAM_SHUTDOWN_CANONICAL_DELEGATION_REQUIRED"));
        assertTrue(source.contains("TEAM_SHUTDOWN_APPROVAL_CANONICAL_SENDER_NOT_MOUNTED"));
        assertTrue(source.contains("TEAM_SHUTDOWN_REJECTION_CANONICAL_SENDER_NOT_MOUNTED"));
    }

    @Test
    void legacyShutdownApprovalIsDenyOnly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/TeamManager.java"),
                StandardCharsets.UTF_8);
        String body = methodBody(source, "public void approveShutdown(");

        assertTrue(body.contains("TEAM_SHUTDOWN_APPROVAL_CANONICAL_CONTEXT_REQUIRED"));
        assertFalse(body.contains("deleteTeam("));
        assertFalse(body.contains("getMailbox"));
        assertFalse(body.contains("new MailMessage"));
    }

    @Test
    void legacyShutdownRejectionIsDenyOnly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/team/TeamManager.java"),
                StandardCharsets.UTF_8);
        String body = methodBody(source, "public void rejectShutdown(");

        assertTrue(body.contains("TEAM_SHUTDOWN_REJECTION_CANONICAL_CONTEXT_REQUIRED"));
        assertFalse(body.contains("sendMessage("));
        assertFalse(body.contains("getMailbox"));
        assertFalse(body.contains("new MailMessage"));
    }

    @Test
    void teamToolDoesNotCallTheLegacyRequestSignature() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/operator/tools/TeamTool.java"),
                StandardCharsets.UTF_8);

        assertTrue(source.contains("requestShutdownWithCanonicalContext"));
        assertTrue(source.contains("approveShutdownWithCanonicalContext"));
        assertTrue(source.contains("rejectShutdownWithCanonicalContext"));
        assertFalse(source.contains("requestShutdown(input.teamName()"));
        assertFalse(source.contains("approveShutdown(input.teamName()"));
        assertFalse(source.contains("rejectShutdown(input.teamName()"));
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method signature must exist: " + signature);
        int open = source.indexOf('{', start);
        assertTrue(open >= 0, "method body must open: " + signature);
        int depth = 0;
        for (int index = open; index < source.length(); index++) {
            char current = source.charAt(index);
            if (current == '{') depth++;
            if (current == '}' && --depth == 0) return source.substring(open, index + 1);
        }
        throw new AssertionError("method body did not close: " + signature);
    }
}
