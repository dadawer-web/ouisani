package com.ouisani.aios.core.action;

import com.ouisani.aios.vfs.ChromeBridgeNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Browser/VFS command writes require the same one-shot governed leaf marker. */
class ChromeBridgeCanonicalBoundaryTest {

    @Test
    void legacyWriteCannotSendOrMutateCommandCounters() {
        ChromeBridgeNode bridge = new ChromeBridgeNode("/dev/host/browser");

        assertFalse(bridge.write("{\"action\":\"navigate\",\"url\":\"https://example.test\"}"));
        String state = bridge.read();
        assertTrue(state.contains("\"totalWrites\":0"));
        assertTrue(state.contains("\"totalCommands\":0"));
    }

    @Test
    void governedWriteRequiresNonReusableMarker() {
        ChromeBridgeNode bridge = new ChromeBridgeNode("/dev/host/browser");
        String payload = "{\"action\":\"navigate\",\"url\":\"https://example.test\"}";
        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-browser-boundary", "workflow-browser-boundary", "run-browser-boundary",
                "trace-browser-boundary", "agent-browser-boundary", null, null,
                "node-browser-boundary", 1, "browser", "execute", "/dev/host/browser",
                payload);
        GovernedExecutionToken token = GovernedExecutionToken.issue(action);

        assertFalse(bridge.writeGoverned(payload, null));
        assertFalse(bridge.writeGoverned(payload, token),
                "the test has no browser session, so no external command is sent");
        assertFalse(bridge.writeGoverned(payload, token),
                "a governed marker is one-shot and cannot be reused");
        assertTrue(bridge.read().contains("\"totalCommands\":1"));
    }
}
