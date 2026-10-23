package com.ouisani.aios.core.remote;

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
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline proof for the governed SSH adapter boundary; no SSH host is contacted. */
class SshExecutorCanonicalBoundaryTest {

    @Test
    void legacySshEntryFailsClosedBeforeRunner(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SshExecutor executor = new SshExecutor(runner);

        RemoteResult result = executor.execute(
                RemoteExecutorConfig.ssh("host", "user", "/private/key"),
                "echo must-not-run", tempDir.getAbsolutePath());

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("ssh_requires_governed_executor"));
        assertEquals(0, runner.starts.get());
    }

    @Test
    void governedToolUsesFixedSshArgvAndConsumesTokenOnce(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        SshExecutor executor = new SshExecutor(runner);
        GovernedSshTool.Input input = input(tempDir, "python worker.py");
        ActionEnvelope action = action(input, "action-ssh", "key-ssh");

        GovernedToolExecutor.ExecutionResult result = governed(executor, action, input);

        assertTrue(result.success());
        assertTrue(result.executed());
        assertTrue(result.output() instanceof GovernedSshTool.Output);
        assertTrue(((GovernedSshTool.Output) result.output()).sensitive());
        assertEquals(1, runner.starts.get());
        assertEquals("ssh", runner.commands.getFirst().getFirst());
        assertTrue(runner.commands.getFirst().containsAll(List.of(
                "-i", "/private/key", "-p", "2222",
                "StrictHostKeyChecking=yes", "BatchMode=yes", "researcher@host")));
        assertTrue(runner.commands.getFirst().getLast().contains("python worker.py"));

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.commands.getFirst(), null, null, 60, runner.lastToken.get());
        assertEquals("ssh_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void durableReplayKeepsCanonicalReferencesAndSkipsSshAfterRestart(@TempDir File tempDir)
            throws Exception {
        PathHolder paths = new PathHolder(tempDir.toPath());
        CapturingRunner firstRunner = new CapturingRunner();
        SshExecutor firstExecutor = new SshExecutor(firstRunner);
        GovernedSshTool.Input input = input(tempDir, "python worker.py");
        ActionEnvelope action = action(input, "action-ssh-durable", "key-ssh-durable");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(paths.database())));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, new GovernedSshTool(firstExecutor), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        var stored = firstLedger.findByActionId(new StableId("org-ssh"),
                new StableId("run-ssh"), "action-ssh-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-ssh", stored.organizationId().value());
        assertEquals("run-ssh", stored.runId().value());
        assertEquals("node-ssh", stored.nodeRunId().value());
        assertEquals("agent-ssh", stored.agentInstanceId().value());
        assertEquals("executor-ssh", stored.executorId().value());
        assertEquals("delegation-ssh", stored.delegationId().value());
        assertEquals("policy-ssh", stored.policyDecisionId().value());
        assertEquals("approval-ssh", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());

        CapturingRunner restartedRunner = new CapturingRunner();
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(paths.database())));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, new GovernedSshTool(new SshExecutor(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, tempDir.getAbsolutePath()),
                        allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertEquals(0, restartedRunner.starts.get());
    }

    private static GovernedSshTool.Input input(File tempDir, String command) {
        return new GovernedSshTool.Input(
                new RemoteExecutorConfig("ssh", "host", 2222, "researcher", "/private/key",
                        "/known/hosts", null, null, 0, 0, 0, null,
                        null, null, null, null, null, 60,
                        Map.of("SAFE_FLAG", "enabled")), command, tempDir.getAbsolutePath());
    }

    private static ActionEnvelope action(GovernedSshTool.Input input,
                                         String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-ssh", "workflow-ssh", "run-ssh", "trace-ssh", "agent-ssh", null,
                "delegation-ssh", "node-ssh", 1, "ssh_command", "execute", "ssh://host",
                input.toJson(), actionId, idempotencyKey, "executor-ssh", "policy-ssh",
                "approval-ssh");
    }

    private static GovernedToolExecutor.ExecutionResult governed(
            SshExecutor executor, ActionEnvelope action, GovernedSshTool.Input input) {
        return new GovernedToolExecutor(ActionGate.instance()).execute(
                action, new GovernedSshTool(executor), input,
                new ToolContext(action.agentId(), null, input.workingDir()), allowingChecker());
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    com.ouisani.aios.core.tool.Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("ssh boundary fixture", "test");
            }
        };
    }

    private static final class CapturingRunner implements GovernedCommandRunner {
        private final AtomicInteger starts = new AtomicInteger();
        private final List<List<String>> commands = new ArrayList<>();
        private final AtomicReference<GovernedExecutionToken> lastToken = new AtomicReference<>();

        @Override
        public CommandResult run(List<String> command, Map<String, String> env,
                                 File workingDir, long timeoutSeconds) {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            return CommandResult.ok("ssh-result");
        }

        @Override
        public CommandResult runGoverned(List<String> command, Map<String, String> env,
                                         File workingDir, long timeoutSeconds,
                                         GovernedExecutionToken token) {
            lastToken.set(token);
            if (token == null || !token.consume()) {
                return new CommandResult(-1, "", "ssh_requires_governed_executor", false);
            }
            return run(command, env, workingDir, timeoutSeconds);
        }
    }

    private record PathHolder(java.nio.file.Path directory) {
        private java.nio.file.Path database() {
            return directory.resolve("control-ssh.db");
        }
    }
}
