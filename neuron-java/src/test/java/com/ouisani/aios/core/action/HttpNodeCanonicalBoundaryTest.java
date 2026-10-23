package com.ouisani.aios.core.action;

import com.ouisani.aios.vfs.HttpNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HTTP VFS writes must not become a second, ungoverned execution boundary. */
class HttpNodeCanonicalBoundaryTest {

    @Test
    void legacyWriteDeniesBeforeParsingOrNetwork() {
        HttpNode node = new HttpNode("/dev/net/http");

        assertFalse(node.write("not-json"));
        assertTrue(node.read().contains("\"status\":\"empty\""));
    }

    @Test
    void governedWriteConsumesOneShotMarkerBeforeAnyRequest() {
        HttpNode node = new HttpNode("/dev/net/http");
        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-http-boundary", "workflow-http-boundary", "run-http-boundary",
                "trace-http-boundary", "agent-http-boundary", null, null,
                "node-http-boundary", 1, "http", "write", "/dev/net/http",
                "{\"method\":\"GET\"}");
        GovernedExecutionToken token = GovernedExecutionToken.issue(action);

        assertFalse(node.writeGoverned("{\"method\":\"GET\"}", null));
        assertFalse(node.writeGoverned("{\"method\":\"GET\"}", token),
                "missing URL is rejected before any HTTP request is issued");
        assertFalse(node.writeGoverned("{\"method\":\"GET\"}", token),
                "a governed marker cannot be reused");
        assertTrue(node.read().contains("\"status\":\"empty\""));
    }
}
