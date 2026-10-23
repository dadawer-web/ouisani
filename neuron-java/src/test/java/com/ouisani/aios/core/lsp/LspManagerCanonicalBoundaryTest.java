package com.ouisani.aios.core.lsp;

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
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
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
 * Boundary tests for the exact LSP ProcessBuilder leaf.  The test never
 * launches a language server; the injected ProcessStarter is the only test
 * substitute, while GovernedToolExecutor remains the real authorization and
 * durable idempotency boundary.
 */
class LspManagerCanonicalBoundaryTest {

    @Test
    void legacyStartServerFailsClosedBeforeProcessStarter(@TempDir Path workspace) {
        AtomicInteger starts = new AtomicInteger();
        LspManager manager = new LspManager((command, root) -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-run", 0, true);
        });

        assertFalse(manager.startServer("python", workspace.toString()));
        assertEquals(0, starts.get(), "legacy LSP start must not reach ProcessBuilder");
    }

    @Test
    void governedStartRejectsMissingTokenBeforeProcessStarter(@TempDir Path workspace) {
        AtomicInteger starts = new AtomicInteger();
        LspManager manager = new LspManager((command, root) -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-run", 0, true);
        });
        StartInput input = new StartInput("python", workspace.toString());
        ActionEnvelope action = envelope(input);

        LspManager.StartResult result = manager.startServerGoverned(
                input.language(), input.workspaceRoot(), action, null);

        assertFalse(result.accepted());
        assertEquals("governance_token_required", result.reasonCode());
        assertEquals(0, starts.get(), "missing canonical token must not reach ProcessBuilder");
    }

    @Test
    void governedFacadeStartsOnlyInjectedProcessAfterAuthorization(@TempDir Path workspace) {
        AtomicInteger starts = new AtomicInteger();
        LspManager manager = new LspManager((command, root) -> {
            starts.incrementAndGet();
            assertEquals(List.of("pylsp"), command);
            assertEquals(workspace.toString(), root);
            return new FinishedProcess("lsp-fixture", 0, true);
        });
        StartInput input = new StartInput("python", workspace.toString());
        ActionEnvelope action = envelope(input);
        AtomicReference<ActionEnvelope> actionRef = new AtomicReference<>(action);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, startTool(manager, actionRef), input,
                        new ToolContext(action.agentId(), null, workspace.toString()),
                        allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, starts.get());
        assertTrue(result.output().toText().contains("started"));
        manager.stopServer("python");
    }

    @Test
    void durableReplayRetainsCanonicalReferencesAndDoesNotRestartProcess(
            @TempDir Path workspace) throws Exception {
        AtomicInteger starts = new AtomicInteger();
        LspManager firstManager = new LspManager((command, root) -> {
            starts.incrementAndGet();
            return new FinishedProcess("durable-lsp", 0, true);
        });
        StartInput input = new StartInput("python", workspace.toString());
        ActionEnvelope action = envelope(input);
        AtomicReference<ActionEnvelope> actionRef = new AtomicReference<>(action);
        Path databasePath = workspace.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult executed = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, startTool(firstManager, actionRef), input,
                        new ToolContext(action.agentId(), null, workspace.toString()),
                        allowingChecker());
        assertTrue(executed.success());

        var stored = firstLedger.findByActionId(
                new StableId("org-lsp"), new StableId("run-lsp"), "action-lsp").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-lsp", stored.organizationId().value());
        assertEquals("run-lsp", stored.runId().value());
        assertEquals("node-lsp", stored.nodeRunId().value());
        assertEquals("agent-lsp", stored.agentInstanceId().value());
        assertEquals("executor-lsp", stored.executorId().value());
        assertEquals("delegation-lsp", stored.delegationId().value());
        assertEquals("policy-lsp", stored.policyDecisionId().value());
        assertEquals("approval-lsp", stored.approvalId().value());
        assertNotNull(stored.resultRef(), "result reference is required for reverse lookup");

        LspManager restartedManager = new LspManager((command, root) -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-restart", 0, true);
        });
        AtomicReference<ActionEnvelope> restartedActionRef = new AtomicReference<>(action);
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, startTool(restartedManager, restartedActionRef), input,
                        new ToolContext(action.agentId(), null, workspace.toString()),
                        allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, starts.get(), "a completed LSP action must not restart after a process restart");
        firstManager.stopServer("python");
        restartedManager.stopServer("python");
    }

    @Test
    void sameActionWithChangedWorkspaceDigestIsRejected(@TempDir Path workspace) throws Exception {
        AtomicInteger starts = new AtomicInteger();
        LspManager manager = new LspManager((command, root) -> {
            starts.incrementAndGet();
            return new FinishedProcess("one-shot", 0, true);
        });
        StartInput original = new StartInput("python", workspace.toString());
        ActionEnvelope action = envelope(original);
        AtomicReference<ActionEnvelope> actionRef = new AtomicReference<>(action);
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());
        Tool<StartInput> tool = startTool(manager, actionRef);

        GovernedToolExecutor.ExecutionResult first = executor.execute(
                action, tool, original, new ToolContext(action.agentId(), null, workspace.toString()),
                allowingChecker());
        assertTrue(first.success());

        Path otherWorkspace = Files.createTempDirectory(workspace, "other-");
        StartInput changed = new StartInput("python", otherWorkspace.toString());
        GovernedToolExecutor.ExecutionResult second = executor.execute(
                action, tool, changed, new ToolContext(action.agentId(), null, otherWorkspace.toString()),
                allowingChecker());

        assertFalse(second.success());
        assertEquals("action_digest_changed", second.errorCode());
        assertEquals(1, starts.get(), "digest drift must not create a second LSP process");
        manager.stopServer("python");
    }

    private static Tool<StartInput> startTool(LspManager manager,
                                               AtomicReference<ActionEnvelope> actionRef) {
        return new Tool<>() {
            @Override public String name() { return LspManager.PROCESS_TOOL_NAME; }
            @Override public String description() { return "governed LSP process start fixture"; }
            @Override public String inputSchema() {
                return "{\"type\":\"object\",\"required\":[\"language\",\"workspaceRoot\"]}";
            }
            @Override public ToolOutput call(StartInput input, ToolContext context) {
                LspManager.StartResult result = manager.startServerGoverned(
                        input.language(), input.workspaceRoot(), actionRef.get(),
                        context == null ? null : context.governedExecutionToken());
                return result.accepted()
                        ? ToolOutput.ok(result.reasonCode())
                        : ToolOutput.fail(result.reasonCode());
            }
        };
    }

    private static ActionEnvelope envelope(StartInput input) {
        return ActionEnvelope.forTool(
                "org-lsp", "workflow-lsp", "run-lsp", "trace-lsp", "agent-lsp", null,
                "delegation-lsp", "node-lsp", 1, LspManager.PROCESS_TOOL_NAME, "execute",
                LspManager.startTarget(input.language()), input.toJson(), "action-lsp", "key-lsp",
                "executor-lsp", "policy-lsp", "approval-lsp");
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

    private record StartInput(String language, String workspaceRoot) implements ToolInput {
        @Override
        public String toJson() {
            return LspManager.startParameters(language, workspaceRoot);
        }
    }

    private static final class FinishedProcess extends Process {
        private final InputStream output;
        private final int exitCode;
        private final AtomicReference<Boolean> alive;

        private FinishedProcess(String output, int exitCode, boolean alive) {
            this.output = new ByteArrayInputStream(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            this.exitCode = exitCode;
            this.alive = new AtomicReference<>(alive);
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { alive.set(false); return exitCode; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return exitCode; }
        @Override public void destroy() { alive.set(false); }
        @Override public Process destroyForcibly() { alive.set(false); return this; }
        @Override public boolean isAlive() { return alive.get(); }
        @Override public long pid() { return 4242L; }
    }
}
