package com.ouisani.aios.core.action;

import com.ouisani.aios.vfs.HostSourceNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostSourceNodeCanonicalBoundaryTest {

    @TempDir
    Path tempDir;

    @Test
    void rawWriteFailsClosedBeforeHostMutation() {
        Path target = tempDir.resolve("raw.txt");
        HostSourceNode node = new HostSourceNode("/factory/raw.txt", target.toString());

        assertFalse(node.write("must-not-write"));
        assertFalse(Files.exists(target));
    }

    @Test
    void governedWriteUsesMatchingCanonicalToken() throws Exception {
        Path target = tempDir.resolve("governed.txt");
        HostSourceNode node = new HostSourceNode("/factory/governed.txt", target.toString());
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-host-source", "workflow-host-source", "run-host-source",
                "trace-host-source", "agent-host-source", null,
                "delegation-host-source", "node-host-source", 1,
                "file_write", "execute", target.toString(), "{\"content\":\"ok\"}");

        assertTrue(node.writeAfterGovernance("ok", action, GovernedExecutionToken.issue(action)));
        assertTrue(Files.exists(target));
        assertTrue(Files.readString(target).equals("ok"));
    }

    @Test
    void governedWriteRejectsTokenForAnotherAction() {
        Path target = tempDir.resolve("mismatch.txt");
        HostSourceNode node = new HostSourceNode("/factory/mismatch.txt", target.toString());
        ActionEnvelope issuedFor = ActionEnvelope.forTool(
                "org-host-source", "workflow-host-source", "run-host-source",
                "trace-host-source", "agent-host-source", null,
                "delegation-host-source", "node-host-source", 1,
                "file_write", "execute", target.toString(), "{\"content\":\"one\"}");
        ActionEnvelope supplied = ActionEnvelope.forTool(
                "org-host-source", "workflow-host-source", "run-host-source",
                "trace-host-source", "agent-host-source", null,
                "delegation-host-source", "node-host-source", 1,
                "file_write", "execute", target.toString(), "{\"content\":\"two\"}");

        assertFalse(node.writeAfterGovernance("two", supplied,
                GovernedExecutionToken.issue(issuedFor)));
        assertFalse(Files.exists(target));
    }
}
