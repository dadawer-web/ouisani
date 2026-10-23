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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline proof for the governed SCP caller; no SCP host or network is used. */
class ScpFileTransferCanonicalBoundaryTest {

    @Test
    void legacyTransferFailsClosedBeforeRunner(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        ScpFileTransfer transfer = new ScpFileTransfer(runner);

        RemoteResult result = transfer.upload(
                config(), tempDir.toPath().resolve("payload.txt").toString(), "/remote/payload.txt");

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("scp_requires_governed_executor"));
        assertEquals(0, runner.starts.get());
        assertNull(runner.lastCommand.get());
    }

    @Test
    void governedToolUsesFixedScpArgvAndConsumesTokenOnce(@TempDir File tempDir) {
        CapturingRunner runner = new CapturingRunner();
        ScpFileTransfer transfer = new ScpFileTransfer(runner);
        GovernedScpTool.Input input = GovernedScpTool.Input.upload(
                config(), tempDir.toPath().resolve("payload.txt").toString(), "/remote/payload.txt");
        ActionEnvelope action = action(input, "action-scp-token", "key-scp-token");

        GovernedToolExecutor.ExecutionResult result = governed(transfer, action, input);

        assertTrue(result.success());
        assertTrue(result.executed());
        assertTrue(result.output() instanceof GovernedScpTool.Output);
        assertTrue(((GovernedScpTool.Output) result.output()).sensitive());
        assertEquals(1, runner.starts.get());
        assertEquals(List.of("scp", "-r", "-i", "/private/scp-key", "-P", "2222",
                "-o", "StrictHostKeyChecking=yes", "-o", "BatchMode=yes", "-o",
                "UserKnownHostsFile=/known/hosts", input.localPath(),
                "researcher@host:/remote/payload.txt"),
                runner.lastCommand.get());

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.lastCommand.get(), null, null, 60, runner.lastToken.get());
        assertEquals("scp_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void serializedInputContainsFingerprintsNotPathsOrCredentials(@TempDir File tempDir) {
        String localPath = tempDir.toPath().resolve("private-payload.txt").toString();
        RemoteExecutorConfig config = config();
        GovernedScpTool.Input input = GovernedScpTool.Input.download(
                config, "/remote/private-payload.txt", localPath);

        String json = input.toJson();

        assertTrue(json.contains("configDigest"));
        assertTrue(json.contains("localPathDigest"));
        assertTrue(json.contains("remotePathDigest"));
        assertFalse(json.contains("/private/scp-key"));
        assertFalse(json.contains("/known/hosts"));
        assertFalse(json.contains(localPath));
        assertFalse(json.contains("private-payload"));
        assertFalse(json.contains("ssh-secret"));
    }

    @Test
    void durableReplayPreservesCanonicalReferencesAndSkipsScpAfterRestart(@TempDir File tempDir)
            throws Exception {
        File database = tempDir.toPath().resolve("control-scp.db").toFile();
        CapturingRunner firstRunner = new CapturingRunner();
        ScpFileTransfer firstTransfer = new ScpFileTransfer(firstRunner);
        GovernedScpTool.Input input = GovernedScpTool.Input.upload(
                config(), "/local/payload", "/remote/payload");
        ActionEnvelope action = action(input, "action-scp-durable", "key-scp-durable");
        ActionLedgerRepository firstLedger = ledger(database);

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, new GovernedScpTool(firstTransfer), input,
                        new ToolContext(action.agentId(), null, "/local"), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-scp"), new StableId("run-scp"), "action-scp-durable")
                .orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-scp", stored.organizationId().value());
        assertEquals("run-scp", stored.runId().value());
        assertEquals("node-scp", stored.nodeRunId().value());
        assertEquals("agent-scp", stored.agentInstanceId().value());
        assertEquals("executor-scp", stored.executorId().value());
        assertEquals("delegation-scp", stored.delegationId().value());
        assertEquals("policy-scp", stored.policyDecisionId().value());
        assertEquals("approval-scp", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());

        CapturingRunner restartedRunner = new CapturingRunner();
        ActionLedgerRepository restartedLedger = ledger(database);
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, new GovernedScpTool(new ScpFileTransfer(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, "/local"), allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertEquals(0, restartedRunner.starts.get());
    }

    private static RemoteExecutorConfig config() {
        return new RemoteExecutorConfig("ssh", "host", 2222, "researcher", "/private/scp-key",
                "/known/hosts", null, null, 0, 0, 0, null,
                null, null, "ssh-secret", null, null, 60,
                Map.of("SAFE_FLAG", "enabled"));
    }

    private static ActionEnvelope action(GovernedScpTool.Input input,
                                         String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-scp", "workflow-scp", "run-scp", "trace-scp", "agent-scp", "parent-scp",
                "delegation-scp", "node-scp", 1, "scp_transfer", input.operation(),
                "scp://host/remote", input.toJson(), actionId, idempotencyKey, "executor-scp",
                "policy-scp", "approval-scp");
    }

    private static GovernedToolExecutor.ExecutionResult governed(
            ScpFileTransfer transfer, ActionEnvelope action, GovernedScpTool.Input input) {
        return new GovernedToolExecutor(ActionGate.instance()).execute(
                action, new GovernedScpTool(transfer), input,
                new ToolContext(action.agentId(), null, input.localPath()), allowingChecker());
    }

    private static ActionLedgerRepository ledger(File database) {
        return new ActionLedgerRepository(new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(database.toPath())));
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    com.ouisani.aios.core.tool.Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("scp boundary fixture", "test");
            }
        };
    }

    private static final class CapturingRunner implements GovernedCommandRunner {
        private final AtomicInteger starts = new AtomicInteger();
        private final AtomicReference<List<String>> lastCommand = new AtomicReference<>();
        private final AtomicReference<GovernedExecutionToken> lastToken = new AtomicReference<>();

        @Override
        public CommandResult run(List<String> command, Map<String, String> env,
                                 File workingDir, long timeoutSeconds) {
            starts.incrementAndGet();
            lastCommand.set(List.copyOf(command));
            return CommandResult.ok("scp-result");
        }

        @Override
        public CommandResult runGoverned(List<String> command, Map<String, String> env,
                                         File workingDir, long timeoutSeconds,
                                         GovernedExecutionToken token) {
            lastToken.set(token);
            if (token == null || !token.consume()) {
                return new CommandResult(-1, "", "scp_requires_governed_executor", false);
            }
            return run(command, env, workingDir, timeoutSeconds);
        }
    }
}
