package com.ouisani.aios.core.sandbox;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.BashTool;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Canonical boundary tests for the LocalBackend process leaf.
 * No shell, Docker, network, model, or external provider is started here.
 */
class LocalBackendCanonicalBoundaryTest {

    @TempDir
    Path tempDir;

    @Test
    void rawFileWriteFailsClosedBeforeFilesystemMutation() throws Exception {
        Path target = tempDir.resolve("raw-write.txt");
        LocalBackend backend = new LocalBackend((shell, command, options) ->
                new FinishedProcess("must-not-run", 0));

        assertFalse(backend.write_file(target.toString(), "must-not-write"));
        assertFalse(Files.exists(target));
    }

    @Test
    void rawFileDeleteFailsClosedBeforeFilesystemMutation() throws Exception {
        Path target = tempDir.resolve("raw-delete.txt");
        Files.writeString(target, "must-remain");
        LocalBackend backend = new LocalBackend((shell, command, options) ->
                new FinishedProcess("must-not-run", 0));

        assertFalse(backend.delete_path(target.toString()));
        assertTrue(Files.exists(target));
    }

    @Test
    void rawExecShellFailsClosedBeforeProcessStarter() {
        AtomicInteger starts = new AtomicInteger();
        LocalBackend backend = new LocalBackend((shell, command, options) -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-run", 0);
        });

        ExecResult result = backend.exec_shell("echo must-not-run", ExecOptions.DEFAULT);

        assertFalse(result.success());
        assertEquals("shell_requires_governed_executor", result.errorMessage());
        assertEquals(0, starts.get());
    }

    @Test
    void governedEntryFailsClosedWithoutOpaqueToken() {
        AtomicInteger starts = new AtomicInteger();
        LocalBackend backend = new LocalBackend((shell, command, options) -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-run", 0);
        });
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-local-shell", "workflow-local-shell", "run-local-shell",
                "trace-local-shell", "agent-local-shell", null,
                "delegation-local-shell", "node-local-shell", 1,
                "bash", "execute", "local-shell", "{\"command\":\"echo blocked\"}");

        ExecResult result = backend.exec_shell_governed(
                "echo blocked", ExecOptions.DEFAULT, action, null, () -> true);

        assertFalse(result.success());
        assertEquals("governance_token_required", result.errorMessage());
        assertEquals(0, starts.get());
    }

    @Test
    void governedExecutionUsesInjectedStarterOnlyAfterCanonicalContext() {
        AtomicInteger starts = new AtomicInteger();
        LocalBackend backend = new LocalBackend((shell, command, options) -> {
            starts.incrementAndGet();
            assertEquals("echo governed", command);
            return new FinishedProcess("governed-shell", 0);
        });
        BashTool tool = new BashTool();
        BashTool.Input input = new BashTool.Input("echo governed");
        ActionEnvelope action = action(input, tool.name(), "action-local-shell");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input,
                        new ToolContext(action.agentId(), null, tempDir.toString(), backend),
                        allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, starts.get());
        assertTrue(result.output().toText().contains("governed-shell"));
    }

    @Test
    void durableReplayReturnsCanonicalEvidenceReferencesWithoutRestartingProcess() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        LocalBackend backend = new LocalBackend((shell, command, options) -> {
            starts.incrementAndGet();
            return new FinishedProcess("durable-shell", 0);
        });
        BashTool tool = new BashTool();
        BashTool.Input input = new BashTool.Input("echo durable");
        ActionEnvelope action = action(input, tool.name(), "action-local-shell-durable");
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("control.db")));

        GovernedToolExecutor first = new GovernedToolExecutor(
                ActionGate.instance(), new ActionLedgerRepository(database));
        GovernedToolExecutor.ExecutionResult executed = first.execute(
                action, tool, input,
                new ToolContext(action.agentId(), null, tempDir.toString(), backend),
                allowingChecker());

        assertTrue(executed.success());
        ActionLedgerRepository ledger = new ActionLedgerRepository(database, false);
        var stored = ledger.findByActionId(new StableId("org-local-shell"),
                new StableId("run-local-shell"), "action-local-shell-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-local-shell", stored.organizationId().value());
        assertEquals("run-local-shell", stored.runId().value());
        assertEquals("node-local-shell", stored.nodeRunId().value());
        assertEquals("agent-local-shell", stored.agentInstanceId().value());
        assertEquals("executor-local-shell", stored.executorId().value());
        assertEquals("delegation-local-shell", stored.delegationId().value());
        assertEquals("policy-local-shell", stored.policyDecisionId().value());
        assertEquals("approval-local-shell", stored.approvalId().value());
        assertNotNull(stored.resultRef(), "结果必须可通过 ledger 引用反查");

        LocalBackend restartedBackend = new LocalBackend((shell, command, options) -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-restart", 0);
        });
        GovernedToolExecutor restarted = new GovernedToolExecutor(
                ActionGate.instance(), new ActionLedgerRepository(database));
        GovernedToolExecutor.ExecutionResult replay = restarted.execute(
                action, tool, input,
                new ToolContext(action.agentId(), null, tempDir.toString(), restartedBackend),
                allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, starts.get(), "重启后的已完成 shell 不得再次启动进程");
    }

    @Test
    void changedParametersCannotReuseTheSameProcessAction() {
        AtomicInteger starts = new AtomicInteger();
        LocalBackend backend = new LocalBackend((shell, command, options) -> {
            starts.incrementAndGet();
            return new FinishedProcess("once", 0);
        });
        BashTool tool = new BashTool();
        BashTool.Input firstInput = new BashTool.Input("echo first");
        ActionEnvelope action = action(firstInput, tool.name(), "action-local-shell-digest");
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());
        ToolContext context = new ToolContext(action.agentId(), null, tempDir.toString(), backend);

        assertTrue(executor.execute(action, tool, firstInput, context, allowingChecker()).success());
        GovernedToolExecutor.ExecutionResult changed = executor.execute(
                action, tool, new BashTool.Input("echo changed"), context, allowingChecker());

        assertFalse(changed.success());
        assertEquals("action_digest_changed", changed.errorCode());
        assertEquals(1, starts.get());
    }

    private ActionEnvelope action(BashTool.Input input, String toolName, String actionId) {
        return ActionEnvelope.forTool(
                "org-local-shell", "workflow-local-shell", "run-local-shell",
                "trace-local-shell", "agent-local-shell", null,
                "delegation-local-shell", "node-local-shell", 1,
                toolName, "execute", tempDir.toString(), input.toJson(),
                actionId, "key-" + actionId, "executor-local-shell",
                "policy-local-shell", "approval-local-shell");
    }

    private PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("test fixture", "test");
            }
        };
    }

    private static final class FinishedProcess extends Process {
        private final InputStream output;
        private final int exitCode;

        private FinishedProcess(String output, int exitCode) {
            this.output = new ByteArrayInputStream(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            this.exitCode = exitCode;
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exitCode; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return exitCode; }
        @Override public void destroy() { }
        @Override public Process destroyForcibly() { return this; }
        @Override public boolean isAlive() { return false; }
    }
}
