package com.ouisani.aios.core.action;

import com.ouisani.aios.vfs.WebSocketNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** A reconnecting VFS WebSocket must never replay an ungoverned frame. */
class WebSocketNodeCanonicalBoundaryTest {

    @Test
    void legacyWriteCannotSendOrQueue() {
        WebSocketNode node = new WebSocketNode("/dev/ws/canonical-boundary");

        assertFalse(node.write("sensitive-command"));
        assertEquals(0, node.sendQueueSize());
        assertEquals(0, node.totalSent());
    }

    @Test
    void governedWriteNeedsLiveConnectionAndOneShotMarker() {
        WebSocketNode node = new WebSocketNode("/dev/ws/canonical-boundary");
        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-ws-boundary", "workflow-ws-boundary", "run-ws-boundary",
                "trace-ws-boundary", "agent-ws-boundary", null, null,
                "node-ws-boundary", 1, "websocket", "write", "/dev/ws/canonical-boundary",
                "sensitive-command");
        GovernedExecutionToken token = GovernedExecutionToken.issue(action);

        assertFalse(node.writeGoverned("sensitive-command", null));
        assertFalse(node.writeGoverned("sensitive-command", token),
                "a disconnected socket must not queue or replay the frame");
        assertFalse(node.writeGoverned("sensitive-command", token),
                "the governed marker is one-shot");
        assertEquals(0, node.sendQueueSize());
        assertEquals(0, node.totalSent());
    }
}
