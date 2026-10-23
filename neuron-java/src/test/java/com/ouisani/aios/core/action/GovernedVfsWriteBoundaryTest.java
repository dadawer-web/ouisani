package com.ouisani.aios.core.action;

import com.ouisani.aios.core.VfsManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GovernedVfsWriteBoundaryTest {

    @TempDir
    Path tempDir;

    private final VfsManager vfs = VfsManager.instance();
    private String prefix;

    @AfterEach
    void cleanup() {
        if (prefix != null) vfs.unregisterPhysicalWorkspace(prefix);
    }

    @Test
    void vfsWriteRequiresExplicitActionAndDigestProof() {
        vfs.init();
        prefix = "/p0-11-a-" + System.nanoTime();
        vfs.registerPhysicalWorkspace(prefix, tempDir.toString());
        String path = prefix + "/approved.txt";
        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-p0-11-a", "workflow-p0-11-a", "run-p0-11-a", "trace-p0-11-a",
                "agent-p0-11-a", null, null, "node-p0-11-a", 1,
                "file_write", "execute", path,
                "{\"path\":\"" + path + "\",\"content\":\"ok\"}");

        assertTrue(vfs.writeTextGoverned(path, "ok", action.tenantId(), action,
                GovernedExecutionToken.issue(action), () -> true));
        assertEquals("ok", vfs.readText(path));
        assertFalse(vfs.writeTextGoverned(path, "bad", action.tenantId(), action,
                GovernedExecutionToken.issue(action), () -> false));
    }

    @Test
    void vfsWriteRejectsMissingActionAndOutOfScopeTarget() {
        vfs.init();
        prefix = "/p0-11-a-" + System.nanoTime();
        vfs.registerPhysicalWorkspace(prefix, tempDir.toString());
        String path = prefix + "/blocked.txt";
        assertFalse(vfs.writeTextGoverned(path, "blocked", null, null, null, () -> true));

        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-p0-11-a", "workflow-p0-11-a", "run-p0-11-a", "trace-p0-11-a",
                "agent-p0-11-a", null, null, "node-p0-11-a", 1,
                "file_write", "execute", prefix + "/other.txt", "{\"value\":1}");
        AtomicBoolean digest = new AtomicBoolean(true);
        assertFalse(vfs.writeTextGoverned(path, "blocked", action.tenantId(), action,
                GovernedExecutionToken.issue(action), digest::get));
        assertFalse(vfs.exists(path));
    }
}
