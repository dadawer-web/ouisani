package com.ouisani.aios.core.sandbox;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline boundary proof for the experimental Docker sandbox.  The real
 * governed executor and durable Action Ledger are exercised; Docker itself is
 * replaced only by an injected deterministic Process fixture.
 */
class DockerSandboxProviderCanonicalBoundaryTest {

    @Test
    void legacySandboxEntryFailsClosedBeforeScriptOrProcess(@TempDir Path tempDir) throws Exception {
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger scripts = new AtomicInteger();
        DockerSandboxProvider provider = provider(tempDir, starts, new ArrayList<>(), scripts);

        String result = provider.executeCode("print('secret')", "main.py");

        assertEquals("ERROR: docker_sandbox_requires_governed_executor", result);
        assertEquals(0, starts.get());
        assertEquals(0, scripts.get());
    }

    @Test
    void dockerToolWithoutGovernedTokenFailsClosed(@TempDir Path tempDir) throws Exception {
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger scripts = new AtomicInteger();
        DockerSandboxProvider provider = provider(tempDir, starts, new ArrayList<>(), scripts);

        ToolOutput result = new DockerSandboxTool(provider).call(
                new DockerSandboxTool.Input("print('secret')", "main.py"),
                new ToolContext("agent-docker", null, tempDir.toString()));

        assertFalse(result.success());
        assertEquals("ERROR: docker_sandbox_requires_governed_executor", result.toText());
        assertEquals(0, starts.get());
        assertEquals(0, scripts.get());
    }

    @Test
    void governedDockerUsesHardenedCommandAndIsIdempotent(@TempDir Path tempDir) throws Exception {
        List<List<String>> commands = new ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger scripts = new AtomicInteger();
        DockerSandboxProvider provider = provider(tempDir, starts, commands, scripts);
        DockerSandboxTool.Input input = new DockerSandboxTool.Input(
                "print('secret')", "main.py");
        DockerSandboxTool tool = new DockerSandboxTool(provider);
        ActionEnvelope action = action(input, "action-docker", "key-docker");
        var executor = new com.ouisani.aios.core.action.GovernedToolExecutor(ActionGate.instance());

        var first = executor.execute(action, tool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        var second = executor.execute(action, tool, input,
                new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertTrue(first.executed());
        assertTrue(second.success());
        assertTrue(second.duplicate());
        assertEquals(1, starts.get());
        assertEquals(1, scripts.get());
        assertEquals(1, commands.size());
        List<String> command = commands.getFirst();
        assertEquals("docker", command.getFirst());
        assertTrue(command.containsAll(List.of("--network", "none", "--read-only",
                "--cap-drop", "ALL", "--pids-limit", "64")));
        assertTrue(command.contains("python"));
        assertTrue(command.stream().noneMatch("print('secret')"::equals));
    }

    @Test
    void durableReplayPreservesCanonicalReferencesAndSkipsDockerAfterRestart(@TempDir Path tempDir)
            throws Exception {
        List<List<String>> firstCommands = new ArrayList<>();
        AtomicInteger firstStarts = new AtomicInteger();
        AtomicInteger firstScripts = new AtomicInteger();
        DockerSandboxProvider firstProvider = provider(tempDir, firstStarts, firstCommands, firstScripts);
        DockerSandboxTool.Input input = new DockerSandboxTool.Input("print('secret')", "main.py");
        ActionEnvelope action = action(input, "action-docker-durable", "key-docker-durable");
        Path databasePath = tempDir.resolve("control-docker.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        var first = new com.ouisani.aios.core.action.GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, new DockerSandboxTool(firstProvider), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstStarts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-docker"), new StableId("run-docker"),
                "action-docker-durable").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-docker", stored.organizationId().value());
        assertEquals("run-docker", stored.runId().value());
        assertEquals("node-docker", stored.nodeRunId().value());
        assertEquals("agent-docker", stored.agentInstanceId().value());
        assertEquals("executor-docker", stored.executorId().value());
        assertEquals("delegation-docker", stored.delegationId().value());
        assertEquals("policy-docker", stored.policyDecisionId().value());
        assertEquals("approval-docker", stored.approvalId().value());
        assertNotNull(stored.resultRef());

        AtomicInteger restartedStarts = new AtomicInteger();
        AtomicInteger restartedScripts = new AtomicInteger();
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        var replay = new com.ouisani.aios.core.action.GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action,
                        new DockerSandboxTool(provider(tempDir, restartedStarts,
                                new ArrayList<>(), restartedScripts)), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(0, restartedStarts.get(), "completed Docker action must not relaunch after restart");
        assertEquals(0, restartedScripts.get());
    }

    private static DockerSandboxProvider provider(Path tempDir, AtomicInteger starts,
                                                   List<List<String>> commands,
                                                   AtomicInteger scripts) {
        return new DockerSandboxProvider("python:3.10", command -> {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            return new FinishedProcess("sandbox-result", 0);
        }, () -> null, (prefix, suffix) -> {
            Path path = tempDir.resolve(prefix + scripts.incrementAndGet() + suffix);
            return path;
        });
    }

    private static ActionEnvelope action(DockerSandboxTool.Input input,
                                         String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-docker", "workflow-docker", "run-docker", "trace-docker",
                "agent-docker", null, "delegation-docker", "node-docker", 1,
                "docker_sandbox", "execute", "docker://python:3.10", input.toJson(),
                actionId, idempotencyKey, "executor-docker", "policy-docker",
                "approval-docker");
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    com.ouisani.aios.core.tool.Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("test fixture", "test");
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
        @Override public long pid() { return 5657L; }
    }
}
