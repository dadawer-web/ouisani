package com.ouisani.aios.user.apps.omnifactory;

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
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline boundary proof for the experimental ExternalAgentRunner Process path. */
class ExternalAgentRunnerCanonicalBoundaryTest {

    @Test
    void compatibilityBoundaryFailsClosedBeforePromptOrProcess(@TempDir Path tempDir) {
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger starts = new AtomicInteger();
        ExternalAgentExecutionBoundary boundary = ExternalAgentExecutionBoundary.failClosed();

        ExternalAgentExecutionBoundary.Request request = request(tempDir, "prompt-secret");
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> boundary.execute(request));

        assertEquals("external_agent_requires_governed_executor", failure.getMessage());
        assertEquals(0, writes.get());
        assertEquals(0, starts.get());
    }

    @Test
    void governedBoundaryBindsFixedInputAndKeepsSensitiveValuesOutOfJson(
            @TempDir Path tempDir) throws Exception {
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        List<List<String>> commands = new ArrayList<>();
        GovernedExternalAgentTool tool = new GovernedExternalAgentTool(
                (command, environment, workingDirectory) -> {
                    starts.incrementAndGet();
                    commands.add(List.copyOf(command));
                    assertEquals("environment-secret", environment.get("SECRET"));
                    return new FinishedProcess("external-secret-result", 0);
                },
                (prompt, workingDirectory, fileName) -> {
                    writes.incrementAndGet();
                    Path file = workingDirectory.resolve(fileName).normalize();
                    Files.createDirectories(workingDirectory);
                    Files.writeString(file, prompt, StandardCharsets.UTF_8);
                    return file;
                });

        ExternalAgentExecutionBoundary.Request request = new ExternalAgentExecutionBoundary.Request(
                "custom", "cat {prompt}", tempDir.toString(), 5,
                Map.of("SECRET", "environment-secret"), "raw", true,
                "request.txt", "prompt-secret");
        GovernedExternalAgentTool.Input input = GovernedExternalAgentTool.Input.from(request);
        assertFalse(input.toJson().contains("prompt-secret"));
        assertFalse(input.toJson().contains("environment-secret"));
        assertFalse(input.toJson().contains("cat {prompt}"));

        ActionEnvelope action = action(input, "action-external-1", "key-external-1");
        Path databasePath = tempDir.resolve("external-agent.db");
        ActionLedgerRepository ledger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance(), ledger);
        GovernedExternalAgentExecutionBoundary boundary =
                new GovernedExternalAgentExecutionBoundary(
                        executor, tool, action,
                        new ToolContext(action.agentId(), null, tempDir.toString()),
                        allowingChecker());

        String output = boundary.execute(request);

        assertEquals("external-secret-result\n", output);
        assertEquals(1, starts.get());
        assertEquals(1, writes.get());
        assertEquals(List.of("bash", "-c", "cat '" + tempDir
                .toAbsolutePath().normalize().resolve("request.txt") + "'"), commands.getFirst());

        var stored = ledger.findByActionId(new StableId("org-external"),
                new StableId("run-external"), "action-external-1").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-external", stored.organizationId().value());
        assertEquals("run-external", stored.runId().value());
        assertEquals("node-external", stored.nodeRunId().value());
        assertEquals("agent-external", stored.agentInstanceId().value());
        assertEquals("executor-external", stored.executorId().value());
        assertEquals("delegation-external", stored.delegationId().value());
        assertEquals("policy-external", stored.policyDecisionId().value());
        assertEquals("approval-external", stored.approvalId().value());
        assertNotNull(stored.resultRef());
        assertEquals("sensitive_output_omitted", stored.resultSummary());

        AtomicInteger restartedStarts = new AtomicInteger();
        GovernedExternalAgentTool restartedTool = new GovernedExternalAgentTool(
                (command, environment, workingDirectory) -> {
                    restartedStarts.incrementAndGet();
                    return new FinishedProcess("must-not-run", 0);
                },
                (prompt, workingDirectory, fileName) -> {
                    throw new AssertionError("replayed action must not write a prompt");
                });
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, restartedTool, input,
                        new ToolContext(action.agentId(), null, tempDir.toString()),
                        allowingChecker());

        assertFalse(replay.success());
        assertEquals("sensitive_result_not_replayable", replay.errorCode());
        assertEquals(0, restartedStarts.get());
    }

    @Test
    void changedPromptDigestIsRejectedBeforePromptWrite(@TempDir Path tempDir) throws Exception {
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger starts = new AtomicInteger();
        GovernedExternalAgentTool tool = new GovernedExternalAgentTool(
                (command, environment, workingDirectory) -> {
                    starts.incrementAndGet();
                    return new FinishedProcess("must-not-run", 0);
                },
                (prompt, workingDirectory, fileName) -> {
                    writes.incrementAndGet();
                    return tempDir.resolve(fileName);
                });
        GovernedExternalAgentTool.Input original = GovernedExternalAgentTool.Input.from(
                request(tempDir, "original-prompt"));
        GovernedExternalAgentTool.Input changed = GovernedExternalAgentTool.Input.from(
                request(tempDir, "changed-prompt"));
        ActionEnvelope action = action(original, "action-external-2", "key-external-2");
        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(
                ActionGate.instance()).execute(action, tool, changed,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertFalse(result.success());
        assertEquals("action_digest_changed", result.errorCode());
        assertEquals(0, writes.get());
        assertEquals(0, starts.get());
    }

    @Test
    void processFailureAfterStartBecomesInDoubtAndCannotReplay(@TempDir Path tempDir)
            throws Exception {
        AtomicInteger starts = new AtomicInteger();
        GovernedExternalAgentTool tool = new GovernedExternalAgentTool(
                (command, environment, workingDirectory) -> {
                    starts.incrementAndGet();
                    return new FinishedProcessWithBrokenOutput();
                },
                (prompt, workingDirectory, fileName) -> tempDir.resolve(fileName));
        GovernedExternalAgentTool.Input input = GovernedExternalAgentTool.Input.from(
                request(tempDir, "in-doubt-prompt"));
        ActionEnvelope action = action(input, "action-external-3", "key-external-3");
        Path databasePath = tempDir.resolve("external-agent-in-doubt.db");
        ActionLedgerRepository ledger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), ledger).execute(action, tool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        assertFalse(first.success());
        assertEquals("action_in_doubt", first.errorCode());
        assertEquals(1, starts.get());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult retry = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(action, tool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        assertFalse(retry.success());
        assertEquals("action_in_doubt", retry.errorCode());
        assertEquals(1, starts.get());
    }

    private static ExternalAgentExecutionBoundary.Request request(Path tempDir, String prompt) {
        return new ExternalAgentExecutionBoundary.Request(
                "custom", "cat {prompt}", tempDir.toString(), 5,
                Map.of("SECRET", "environment-secret"), "raw", true,
                "request.txt", prompt);
    }

    private static ActionEnvelope action(GovernedExternalAgentTool.Input input,
                                         String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-external", "workflow-external", "run-external", "trace-external",
                "agent-external", "parent-external", "delegation-external", "node-external", 1,
                "external_agent", "execute", "external-agent", input.toJson(),
                actionId, idempotencyKey, "executor-external", "policy-external", "approval-external");
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("external agent boundary fixture", "test");
            }
        };
    }

    private static class FinishedProcess extends Process {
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
        @Override public long pid() { return 12759L; }
    }

    private static final class FinishedProcessWithBrokenOutput extends FinishedProcess {
        private FinishedProcessWithBrokenOutput() {
            super("ignored", 0);
        }

        @Override public InputStream getInputStream() {
            return new InputStream() {
                @Override public int read() throws IOException {
                    throw new IOException("output unavailable");
                }
            };
        }
    }
}
