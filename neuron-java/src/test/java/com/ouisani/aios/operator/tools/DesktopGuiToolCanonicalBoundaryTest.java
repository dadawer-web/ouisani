package com.ouisani.aios.operator.tools;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import com.ouisani.aios.user.bridge.rpa.HostRpaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exact boundary proof for the desktop accessibility Process leaf.  The
 * injected starter and fake process keep the test offline; the real
 * GovernedToolExecutor and durable Action Ledger remain under test.
 */
class DesktopGuiToolCanonicalBoundaryTest {

    @Test
    void rawDesktopGuiCallFailsClosedBeforeAccessibilityProcess() {
        AtomicInteger starts = new AtomicInteger();
        DesktopGuiTool tool = desktopTool(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });

        ToolOutput result = tool.call(input(), new ToolContext("agent-desktop-gui", null, ""));

        assertFalse(result.success());
        assertTrue(result.toText().contains("desktop_gui_requires_governed_executor"));
        assertEquals(0, starts.get(), "raw desktop GUI calls must not reach the process starter");
    }

    @Test
    void governedAccessibilityUsesFixedCommandAndConsumesMarkerOnce() {
        AtomicInteger starts = new AtomicInteger();
        AtomicReference<List<String>> startedCommand = new AtomicReference<>();
        DesktopGuiTool desktopTool = desktopTool(command -> {
            starts.incrementAndGet();
            startedCommand.set(command);
            return fakeProcess();
        });
        AtomicReference<GovernedExecutionToken> token = new AtomicReference<>();
        Tool<DesktopGuiTool.Input> governedTool = governedTool(desktopTool, token);
        ActionEnvelope action = envelope(input());

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, governedTool, input(),
                        new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertTrue(executed.success());
        assertTrue(executed.executed());
        assertEquals(List.of("python3", "scripts/os_ui_bridge.py", "find", "Editor", "Save"),
                startedCommand.get());
        assertEquals(1, starts.get());

        ToolOutput reused = desktopTool.call(input(),
                new ToolContext(action.agentId(), null, "")
                        .withGovernedExecutionToken(token.get()));
        assertFalse(reused.success());
        assertTrue(reused.toText().contains("governance"));
        assertEquals(1, starts.get(), "a captured accessibility token must not start a second process");
    }

    @Test
    void durableReplayRetainsCanonicalReferencesAndDoesNotRestartProbe(@TempDir Path directory)
            throws Exception {
        AtomicInteger starts = new AtomicInteger();
        DesktopGuiTool firstTool = desktopTool(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });
        DesktopGuiTool.Input input = input();
        ActionEnvelope action = envelope(input);
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, governedTool(firstTool, new AtomicReference<>()), input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-desktop-gui"), new StableId("run-desktop-gui"),
                "action-desktop-gui").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-desktop-gui", stored.organizationId().value());
        assertEquals("run-desktop-gui", stored.runId().value());
        assertEquals("node-desktop-gui", stored.nodeRunId().value());
        assertEquals("agent-desktop-gui", stored.agentInstanceId().value());
        assertEquals("executor-desktop-gui", stored.executorId().value());
        assertEquals("delegation-desktop-gui", stored.delegationId().value());
        assertEquals("policy-desktop-gui", stored.policyDecisionId().value());
        assertEquals("approval-desktop-gui", stored.approvalId().value());
        assertNotNull(stored.resultRef(), "result reference is required for reverse lookup");

        DesktopGuiTool restartedTool = desktopTool(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, governedTool(restartedTool, new AtomicReference<>()), input,
                        new ToolContext(action.agentId(), null, directory.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, starts.get(), "a completed accessibility action must not restart after a restart");
    }

    @Test
    void durableDigestDriftIsRejectedWithoutStartingAnotherProbe(@TempDir Path directory)
            throws Exception {
        AtomicInteger starts = new AtomicInteger();
        DesktopGuiTool desktopTool = desktopTool(command -> {
            starts.incrementAndGet();
            return fakeProcess();
        });
        DesktopGuiTool.Input original = input();
        ActionEnvelope action = envelope(original);
        ActionLedgerRepository ledger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(directory.resolve("control.db"))));
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance(), ledger);
        Tool<DesktopGuiTool.Input> governedTool = governedTool(desktopTool, new AtomicReference<>());

        GovernedToolExecutor.ExecutionResult first = executor.execute(
                action, governedTool, original,
                new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());
        assertTrue(first.success());

        DesktopGuiTool.Input changed = new DesktopGuiTool.Input(
                "find_element", "Editor", "Different Save", null);
        GovernedToolExecutor.ExecutionResult second = executor.execute(
                action, governedTool, changed,
                new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());

        assertFalse(second.success());
        assertEquals("action_digest_changed", second.errorCode());
        assertEquals(1, starts.get(), "digest drift must not start another accessibility process");
    }

    private static DesktopGuiTool desktopTool(DesktopGuiTool.NativeProcessStarter starter) {
        return new DesktopGuiTool(null, null, HostRpaManager.getInstance(),
                () -> true, starter);
    }

    private static Tool<DesktopGuiTool.Input> governedTool(
            DesktopGuiTool desktopTool, AtomicReference<GovernedExecutionToken> token) {
        return new Tool<>() {
            @Override public String name() { return desktopTool.name(); }
            @Override public String description() { return "governed desktop accessibility fixture"; }
            @Override public String inputSchema() { return desktopTool.inputSchema(); }
            @Override public ToolOutput call(DesktopGuiTool.Input input, ToolContext context) {
                if (context != null) token.set(context.governedExecutionToken());
                return desktopTool.call(input, context);
            }
        };
    }

    private static DesktopGuiTool.Input input() {
        return new DesktopGuiTool.Input("find_element", "Editor", "Save", null);
    }

    private static ActionEnvelope envelope(DesktopGuiTool.Input input) {
        return ActionEnvelope.forTool(
                "org-desktop-gui", "workflow-desktop-gui", "run-desktop-gui",
                "trace-desktop-gui", "agent-desktop-gui", null,
                "delegation-desktop-gui", "node-desktop-gui", 1,
                "desktop_gui", "execute", "desktop://Editor/Save", input.toJson(),
                "action-desktop-gui", "key-desktop-gui", "executor-desktop-gui",
                "policy-desktop-gui", "approval-desktop-gui");
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("test fixture", "test");
            }
        };
    }

    private static Process fakeProcess() {
        return new FinishedProcess("{\"found\":true,\"x\":10,\"y\":20,\"width\":30,\"height\":40,\"method\":\"uia\"}");
    }

    private static final class FinishedProcess extends Process {
        private final InputStream output;

        private FinishedProcess(String output) {
            this.output = new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { }
        @Override public Process destroyForcibly() { return this; }
        @Override public boolean isAlive() { return false; }
        @Override public long pid() { return 4343L; }
    }
}
