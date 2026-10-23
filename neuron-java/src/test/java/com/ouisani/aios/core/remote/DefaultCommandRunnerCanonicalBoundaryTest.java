package com.ouisani.aios.core.remote;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline proof for the DefaultCommandRunner Process boundary. */
class DefaultCommandRunnerCanonicalBoundaryTest {

    @Test
    void rawRunFailsClosedBeforeNativeProcess(@TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        DefaultCommandRunner runner = runner(starts, new ArrayList<>());

        CommandRunner.CommandResult result = runner.run(
                List.of("sh", "-c", "echo secret"), null, tempDir.toFile(), 5);

        assertEquals(-1, result.exitCode());
        assertEquals("remote_command_requires_governed_executor", result.stderr());
        assertEquals(0, starts.get());
    }

    @Test
    void governedToolUsesFixedArgvAndConsumesOneShotToken(@TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        List<List<String>> commands = new ArrayList<>();
        AtomicReference<com.ouisani.aios.core.action.GovernedExecutionToken> token =
                new AtomicReference<>();
        DefaultCommandRunner runner = runner(starts, commands);
        GovernedCommandTool.Input input = new GovernedCommandTool.Input(
                List.of("sh", "-c", "echo secret"), Map.of("SECRET", "do-not-log"),
                tempDir.toString(), 5);
        GovernedCommandTool delegate = new GovernedCommandTool(runner);
        Tool<GovernedCommandTool.Input> capturingTool = new Tool<>() {
            @Override public String name() { return delegate.name(); }
            @Override public String description() { return delegate.description(); }
            @Override public String inputSchema() { return delegate.inputSchema(); }
            @Override public boolean readOnly() { return delegate.readOnly(); }
            @Override public boolean replayableOutput() { return delegate.replayableOutput(); }
            @Override public ToolOutput call(GovernedCommandTool.Input value, ToolContext context) {
                token.set(context.governedExecutionToken());
                return delegate.call(value, context);
            }
        };
        ActionEnvelope action = action(input, "action-command", "key-command");

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, capturingTool, input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertTrue(result.output() instanceof GovernedCommandTool.Output);
        assertTrue(((GovernedCommandTool.Output) result.output()).sensitive());
        assertEquals(1, starts.get());
        assertEquals(List.of(com.ouisani.aios.core.sandbox.ShellExecutableResolver.resolve("sh"),
                "-c", "echo secret"), commands.getFirst());

        CommandRunner.CommandResult reused = runner.runGoverned(
                input.command(), input.env(), input.workingDirFile(), input.timeoutSeconds(), token.get());
        assertEquals("remote_command_requires_governed_executor", reused.stderr());
        assertEquals(1, starts.get());
    }

    @Test
    void durableReplayKeepsCanonicalReferencesAndNeverReplaysSensitiveOutput(@TempDir Path tempDir)
            throws Exception {
        AtomicInteger starts = new AtomicInteger();
        DefaultCommandRunner runner = runner(starts, new ArrayList<>());
        GovernedCommandTool.Input input = new GovernedCommandTool.Input(
                List.of("sh", "-c", "echo secret-output"), null, tempDir.toString(), 5);
        ActionEnvelope action = action(input, "action-command-durable", "key-command-durable");
        Path databasePath = tempDir.resolve("control-command.db");
        ActionLedgerRepository ledger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor firstExecutor = new GovernedToolExecutor(ActionGate.instance(), ledger);
        GovernedToolExecutor.ExecutionResult first = firstExecutor.execute(
                action, new GovernedCommandTool(runner), input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, starts.get());
        var stored = ledger.findByActionId(new StableId("org-command"),
                new StableId("run-command"), "action-command-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-command", stored.organizationId().value());
        assertEquals("run-command", stored.runId().value());
        assertEquals("node-command", stored.nodeRunId().value());
        assertEquals("agent-command", stored.agentInstanceId().value());
        assertEquals("executor-command", stored.executorId().value());
        assertEquals("delegation-command", stored.delegationId().value());
        assertEquals("policy-command", stored.policyDecisionId().value());
        assertEquals("approval-command", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());

        AtomicInteger restartedStarts = new AtomicInteger();
        DefaultCommandRunner restartedRunner = runner(restartedStarts, new ArrayList<>());
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, new GovernedCommandTool(restartedRunner), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertEquals(0, restartedStarts.get());
    }

    private static DefaultCommandRunner runner(AtomicInteger starts, List<List<String>> commands) {
        return new DefaultCommandRunner((command, env, workingDir) -> {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            return new FinishedProcess("command-result", 0);
        });
    }

    private static ActionEnvelope action(GovernedCommandTool.Input input,
                                         String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-command", "workflow-command", "run-command", "trace-command",
                "agent-command", null, "delegation-command", "node-command", 1,
                "remote_command", "execute", "local://command", input.toJson(),
                actionId, idempotencyKey, "executor-command", "policy-command", "approval-command");
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("command boundary fixture", "test");
            }
        };
    }

    private static final class FinishedProcess extends Process {
        private final InputStream output;
        private final int exitCode;

        private FinishedProcess(String output, int exitCode) {
            this.output = new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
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
        @Override public long pid() { return 12757L; }
    }
}
