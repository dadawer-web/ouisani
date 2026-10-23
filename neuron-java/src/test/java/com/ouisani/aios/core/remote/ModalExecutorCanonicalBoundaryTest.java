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

/** Offline proof for the governed Modal caller; no Modal CLI or network is used. */
class ModalExecutorCanonicalBoundaryTest {

    @Test
    void legacyModalEntryFailsClosedBeforeRunner() {
        CapturingRunner runner = new CapturingRunner();
        ModalExecutor executor = new ModalExecutor(runner);

        RemoteResult result = executor.execute(
                config(), "python worker.py", "/work");

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("modal_requires_governed_executor"));
        assertEquals(0, runner.starts.get());
        assertNull(runner.lastCommand.get());
    }

    @Test
    void governedToolUsesFixedModalArgvAndSecretEnvAndConsumesTokenOnce() {
        CapturingRunner runner = new CapturingRunner();
        ModalExecutor executor = new ModalExecutor(runner);
        GovernedModalTool.Input input = new GovernedModalTool.Input(
                config(), "python worker.py", "/work");
        ActionEnvelope action = action(input, "action-modal-token", "key-modal-token");

        GovernedToolExecutor.ExecutionResult result = governed(executor, action, input);

        assertTrue(result.success());
        assertTrue(result.executed());
        assertTrue(result.output() instanceof GovernedModalTool.Output);
        assertTrue(((GovernedModalTool.Output) result.output()).sensitive());
        assertEquals(1, runner.starts.get());
        assertEquals(List.of("modal", "run", "/work/modal_app.py::process",
                "--args-json", "{\"command\":\"python worker.py\",\"workingDir\":\"/work\",\"EPOCHS\":\"2\"}"),
                runner.lastCommand.get());
        assertEquals("modal-id", runner.lastEnv.get().get("MODAL_TOKEN_ID"));
        assertEquals("modal-secret", runner.lastEnv.get().get("MODAL_TOKEN_SECRET"));
        assertEquals("team-workspace", runner.lastEnv.get().get("MODAL_WORKSPACE"));
        assertFalse(runner.lastCommand.get().toString().contains("modal-secret"));

        CommandRunner.CommandResult reused = runner.runGoverned(
                runner.lastCommand.get(), runner.lastEnv.get(), null, 60, runner.lastToken.get());
        assertEquals("modal_requires_governed_executor", reused.stderr());
        assertEquals(1, runner.starts.get());
    }

    @Test
    void serializedInputContainsFingerprintsNotCommandPathsOrSecrets() {
        GovernedModalTool.Input input = new GovernedModalTool.Input(
                config(), "python private-worker.py --token modal-secret", "/private/work");

        String json = input.toJson();

        assertTrue(json.contains("configDigest"));
        assertTrue(json.contains("commandDigest"));
        assertTrue(json.contains("workingDirDigest"));
        assertFalse(json.contains("modal-secret"));
        assertFalse(json.contains("private-worker.py"));
        assertFalse(json.contains("/private/work"));
        assertFalse(json.contains("/work/modal_app.py"));
    }

    @Test
    void durableReplayPreservesCanonicalReferencesAndSkipsModalAfterRestart(@TempDir File tempDir)
            throws Exception {
        File database = tempDir.toPath().resolve("control-modal.db").toFile();
        CapturingRunner firstRunner = new CapturingRunner();
        ModalExecutor firstExecutor = new ModalExecutor(firstRunner);
        GovernedModalTool.Input input = new GovernedModalTool.Input(
                config(), "python worker.py", "/work");
        ActionEnvelope action = action(input, "action-modal-durable", "key-modal-durable");
        ActionLedgerRepository firstLedger = ledger(database);

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, new GovernedModalTool(firstExecutor), input,
                        new ToolContext(action.agentId(), null, "/work"), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstRunner.starts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-modal"), new StableId("run-modal"), "action-modal-durable")
                .orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-modal", stored.organizationId().value());
        assertEquals("run-modal", stored.runId().value());
        assertEquals("node-modal", stored.nodeRunId().value());
        assertEquals("agent-modal", stored.agentInstanceId().value());
        assertEquals("executor-modal", stored.executorId().value());
        assertEquals("delegation-modal", stored.delegationId().value());
        assertEquals("policy-modal", stored.policyDecisionId().value());
        assertEquals("approval-modal", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());

        CapturingRunner restartedRunner = new CapturingRunner();
        ActionLedgerRepository restartedLedger = ledger(database);
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, new GovernedModalTool(new ModalExecutor(restartedRunner)), input,
                        new ToolContext(action.agentId(), null, "/work"), allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertEquals(0, restartedRunner.starts.get());
    }

    private static RemoteExecutorConfig config() {
        return new RemoteExecutorConfig(
                "modal", null, 22, null, null, null,
                null, null, 0, 0, 0, null,
                "/work/modal_app.py", "process", "modal-id", "modal-secret",
                "team-workspace", 60, Map.of("MODAL_ARG_EPOCHS", "2"));
    }

    private static ActionEnvelope action(GovernedModalTool.Input input,
                                         String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-modal", "workflow-modal", "run-modal", "trace-modal", "agent-modal",
                "parent-modal", "delegation-modal", "node-modal", 1, "modal_command",
                "execute", "modal://configured", input.toJson(), actionId, idempotencyKey,
                "executor-modal", "policy-modal", "approval-modal");
    }

    private static GovernedToolExecutor.ExecutionResult governed(
            ModalExecutor executor, ActionEnvelope action, GovernedModalTool.Input input) {
        return new GovernedToolExecutor(ActionGate.instance()).execute(
                action, new GovernedModalTool(executor), input,
                new ToolContext(action.agentId(), null, input.workingDir()), allowingChecker());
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
                return PermissionDecision.allow("modal boundary fixture", "test");
            }
        };
    }

    private static final class CapturingRunner implements GovernedCommandRunner {
        private final AtomicInteger starts = new AtomicInteger();
        private final AtomicReference<List<String>> lastCommand = new AtomicReference<>();
        private final AtomicReference<Map<String, String>> lastEnv = new AtomicReference<>();
        private final AtomicReference<GovernedExecutionToken> lastToken = new AtomicReference<>();

        @Override
        public CommandResult run(List<String> command, Map<String, String> env,
                                 File workingDir, long timeoutSeconds) {
            starts.incrementAndGet();
            lastCommand.set(List.copyOf(command));
            lastEnv.set(env == null ? null : Map.copyOf(env));
            return CommandResult.ok("modal-result");
        }

        @Override
        public CommandResult runGoverned(List<String> command, Map<String, String> env,
                                         File workingDir, long timeoutSeconds,
                                         GovernedExecutionToken token) {
            lastToken.set(token);
            if (token == null || !token.consume()) {
                return new CommandResult(-1, "", "modal_requires_governed_executor", false);
            }
            return run(command, env, workingDir, timeoutSeconds);
        }
    }
}
