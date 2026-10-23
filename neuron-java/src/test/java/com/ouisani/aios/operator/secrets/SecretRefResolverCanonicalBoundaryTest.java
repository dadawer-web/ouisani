package com.ouisani.aios.operator.secrets;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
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
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Boundary tests for the exact legacy SecretRef exec entry.  The compatibility
 * resolver is fail-closed; the only executable path is the fixed
 * SecretExecTool behind the real GovernedToolExecutor and durable Action Ledger.
 */
class SecretRefResolverCanonicalBoundaryTest {

    private static final String SECRET_COMMAND = "printf top-secret-value";

    @Test
    void legacyResolverRejectsExecWithoutExposingCommand() {
        SecretRef ref = new SecretRef("exec", "fixture", SECRET_COMMAND);

        SecretResolutionException failure = assertThrows(SecretResolutionException.class,
                () -> SecretRefResolver.resolve(ref, Map.of()));

        assertEquals("secret_exec_requires_governed_executor", failure.getMessage());
        assertFalse(failure.getMessage().contains(SECRET_COMMAND));
    }

    @Test
    void directToolCallerFailsClosedBeforeProcessStarter() {
        AtomicInteger starts = new AtomicInteger();
        SecretExecTool tool = new SecretExecTool(command -> {
            starts.incrementAndGet();
            return finishedProcess("must-not-run", 0);
        });

        ToolOutput output = tool.call(new SecretExecTool.Input(
                        new SecretRef("exec", "fixture", SECRET_COMMAND)),
                new ToolContext("agent-secret", null, ""));

        assertFalse(output.success());
        assertEquals("ERROR: secret_exec_requires_governed_executor", output.toText());
        assertEquals(0, starts.get());
    }

    @Test
    void governedExecClaimsOnceAndDurableReplayNeverStoresOrReturnsSecret(
            @TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        SecretExecTool firstTool = new SecretExecTool(command -> {
            starts.incrementAndGet();
            assertEquals(SECRET_COMMAND, command);
            return finishedProcess("top-secret-value", 0);
        });
        SecretExecTool.Input input = new SecretExecTool.Input(
                new SecretRef("exec", "fixture", SECRET_COMMAND));
        ActionEnvelope action = action(input);
        Path databasePath = tempDir.resolve("control.db");

        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor firstExecutor = new GovernedToolExecutor(ActionGate.instance(), firstLedger);

        GovernedToolExecutor.ExecutionResult first = firstExecutor.execute(
                action, firstTool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        GovernedToolExecutor.ExecutionResult duplicate = firstExecutor.execute(
                action, firstTool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals("top-secret-value", first.output().toText());
        assertTrue(duplicate.success());
        assertTrue(duplicate.duplicate());
        assertEquals(1, starts.get(), "same idempotency scope must execute the command once");

        var stored = firstLedger.findByActionId(
                new com.ouisani.aios.core.controlplane.domain.common.StableId("org-secret"),
                new com.ouisani.aios.core.controlplane.domain.common.StableId("run-secret"),
                "action-secret").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-secret", stored.organizationId().value());
        assertEquals("run-secret", stored.runId().value());
        assertEquals("node-secret", stored.nodeRunId().value());
        assertEquals("agent-secret", stored.agentInstanceId().value());
        assertEquals("executor-secret", stored.executorId().value());
        assertEquals("delegation-secret", stored.delegationId().value());
        assertEquals("policy-secret", stored.policyDecisionId().value());
        assertEquals("approval-secret", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());
        assertFalse(stored.resultSummary().contains("top-secret-value"));

        AtomicInteger restartedStarts = new AtomicInteger();
        SecretExecTool restartedTool = new SecretExecTool(command -> {
            restartedStarts.incrementAndGet();
            return finishedProcess("must-not-replay", 0);
        });
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor restartedExecutor = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger);

        GovernedToolExecutor.ExecutionResult replay = restartedExecutor.execute(
                action, restartedTool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertEquals(0, restartedStarts.get(),
                "restart must not execute a completed secret command a second time");
    }

    @Test
    void changedSecretCommandDigestIsRejectedBeforeSecondExecution(@TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        SecretExecTool tool = new SecretExecTool(command -> {
            starts.incrementAndGet();
            return finishedProcess("fixture-secret", 0);
        });
        SecretExecTool.Input original = new SecretExecTool.Input(
                new SecretRef("exec", "fixture", SECRET_COMMAND));
        ActionEnvelope action = action(original);
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());

        GovernedToolExecutor.ExecutionResult first = executor.execute(
                action, tool, original,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        SecretExecTool.Input changed = new SecretExecTool.Input(
                new SecretRef("exec", "fixture", "printf changed-value"));
        GovernedToolExecutor.ExecutionResult drift = executor.execute(
                action, tool, changed,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertFalse(drift.success());
        assertEquals("action_digest_changed", drift.errorCode());
        assertEquals(1, starts.get());
    }

    private static ActionEnvelope action(SecretExecTool.Input input) {
        return ActionEnvelope.forTool(
                "org-secret", "workflow-secret", "run-secret", "trace-secret",
                "agent-secret", null, "delegation-secret", "node-secret", 1,
                SecretExecTool.NAME, "execute", "secret://exec/fixture", input.toJson(),
                "action-secret", "key-secret", "executor-secret", "policy-secret", "approval-secret");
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

    private static Process finishedProcess(String output, int exitCode) {
        return new Process() {
            private final InputStream input = new ByteArrayInputStream(
                    output.getBytes(StandardCharsets.UTF_8));
            private boolean alive = true;

            @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
            @Override public InputStream getInputStream() { return input; }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { alive = false; return exitCode; }
            @Override public boolean waitFor(long timeout, TimeUnit unit) { alive = false; return true; }
            @Override public int exitValue() { return exitCode; }
            @Override public void destroy() { alive = false; }
            @Override public Process destroyForcibly() { alive = false; return this; }
            @Override public boolean isAlive() { return alive; }
            @Override public long pid() { return 4242L; }
        };
    }
}
