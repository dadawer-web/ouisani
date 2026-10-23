package com.ouisani.aios.core.action;

import com.ouisani.aios.vfs.RemoteDeviceMountNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Remote VFS commands must not survive a reconnect without re-authorization. */
class RemoteDeviceMountNodeCanonicalBoundaryTest {

    @Test
    void legacyWriteCannotSendOrBuffer() {
        RemoteDeviceMountNode node = new RemoteDeviceMountNode(
                "/dev/remote/canonical-boundary", "device-canonical-boundary");

        assertFalse(node.write("remote-command"));
        assertEquals(0, node.sendQueueSize());
        assertEquals(0, node.totalSent());
    }

    @Test
    void governedWriteRequiresLiveDeviceAndOneShotMarker() {
        RemoteDeviceMountNode node = new RemoteDeviceMountNode(
                "/dev/remote/canonical-boundary", "device-canonical-boundary");
        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-remote-boundary", "workflow-remote-boundary", "run-remote-boundary",
                "trace-remote-boundary", "agent-remote-boundary", null, null,
                "node-remote-boundary", 1, "remote", "write", "/dev/remote/canonical-boundary",
                "remote-command");
        GovernedExecutionToken token = GovernedExecutionToken.issue(action);

        assertFalse(node.writeGoverned("remote-command", null));
        assertFalse(node.writeGoverned("remote-command", token),
                "offline device must not buffer a frame for later replay");
        assertFalse(node.writeGoverned("remote-command", token),
                "the governed marker is one-shot");
        assertEquals(0, node.sendQueueSize());
        assertEquals(0, node.totalSent());
    }
}
