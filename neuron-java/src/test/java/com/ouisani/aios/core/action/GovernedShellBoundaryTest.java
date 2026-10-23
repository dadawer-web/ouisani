package com.ouisani.aios.core.action;

import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionMode;
import com.ouisani.aios.core.sandbox.BackendBase;
import com.ouisani.aios.core.sandbox.ExecOptions;
import com.ouisani.aios.core.sandbox.ExecResult;
import com.ouisani.aios.core.tool.BashTool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GovernedShellBoundaryTest {

    @Test
    void directBashCallFailsClosedWithoutAnApprovedBackend() {
        AtomicInteger calls = new AtomicInteger();
        ToolContext context = new ToolContext("agent-p0-11-b", null, "", recordingBackend(calls));

        ToolOutput output = new BashTool().call(new BashTool.Input("echo must-not-run"), context);

        assertFalse(output.success());
        assertEquals("ERROR: shell_requires_governed_executor", output.toText());
        assertEquals(0, calls.get());
    }

    @Test
    void approvedShellUsesTheBoundBackendAndDoesNotRunTwice() {
        AtomicInteger calls = new AtomicInteger();
        RecordingBackend backend = recordingBackend(calls);
        BashTool tool = new BashTool();
        BashTool.Input input = new BashTool.Input("echo governed");
        ActionEnvelope action = ActionEnvelope.forTool(
                "tenant-p0-11-b", "workflow-p0-11-b", "run-p0-11-b", "trace-p0-11-b",
                "agent-p0-11-b", null, null, "node-p0-11-b", 1,
                tool.name(), "execute", "", input.toJson());
        ToolContext context = new ToolContext(action.agentId(), null, "", backend);
        PermissionChecker checker = new PermissionChecker();
        checker.setMode(PermissionMode.ACCEPT_EDITS);

        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());
        GovernedToolExecutor.ExecutionResult first = executor.execute(action, tool, input, context, checker);
        GovernedToolExecutor.ExecutionResult second = executor.execute(action, tool, input, context, checker);

        assertTrue(first.success());
        assertTrue(second.duplicate());
        assertEquals(1, calls.get());
    }

    private static RecordingBackend recordingBackend(AtomicInteger calls) {
        return new RecordingBackend(calls);
    }

    private static final class RecordingBackend implements BackendBase {
        private final AtomicInteger calls;

        private RecordingBackend(AtomicInteger calls) {
            this.calls = calls;
        }

        @Override
        public boolean isGoverned() {
            return false;
        }

        @Override public boolean write_file(String path, String content) { return false; }
        @Override public String read_file(String path) { return null; }

        @Override
        public ExecResult exec_shell(String command, ExecOptions options) {
            calls.incrementAndGet();
            return ExecResult.ok("mocked-shell");
        }

        @Override public String join_path(String base, String... child) { return base; }
        @Override public boolean file_exists(String path) { return false; }
        @Override public List<String> list_dir(String dirPath) { return List.of(); }
        @Override public boolean delete_path(String path) { return false; }
        @Override public String backendName() { return "test-recording"; }
    }
}
