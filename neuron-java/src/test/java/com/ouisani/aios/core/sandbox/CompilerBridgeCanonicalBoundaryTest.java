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
 * Offline boundary proof for the Java JIT Process leaf.  The real governed
 * executor and durable Action Ledger are exercised; the native javac process
 * is replaced only by an injected deterministic Process fixture.
 */
class CompilerBridgeCanonicalBoundaryTest {

    @Test
    void legacyJavaCompileFailsClosedBeforeCreatingDirectories(@TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        CompilerBridge bridge = bridge(tempDir, starts, List.of());

        CompilerBridge.CompilationResult result = bridge.compile(
                "public class UnsafeCompile {}", "java");

        assertFalse(result.success());
        assertEquals("jit_compile_requires_governed_executor", result.errorMessage());
        assertEquals(0, starts.get());
        assertFalse(Files.exists(tempDir.resolve("src")));
        assertFalse(Files.exists(tempDir.resolve("out")));
    }

    @Test
    void governedJavaCompileUsesFixedArgvAndConsumesTokenOnce(@TempDir Path tempDir) {
        List<List<String>> commands = new ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        CompilerBridge bridge = bridge(tempDir, starts, commands);
        CompileInput input = new CompileInput("public class SafeCompile {}", "java");
        Tool<CompileInput> tool = compileTool(bridge);
        ActionEnvelope action = action(input);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input, new ToolContext(action.agentId(), null,
                        tempDir.toString()), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, starts.get());
        assertEquals(List.of("javac", "-d",
                tempDir.resolve("out").resolve("jit-1").toString(),
                tempDir.resolve("src").resolve("jit-1").resolve("SafeCompile.java").toString()),
                commands.getFirst());

        ToolOutput reused = tool.call(input,
                new ToolContext(action.agentId(), null, tempDir.toString())
                        .withGovernedExecutionToken(capturedToken));
        assertFalse(reused.success());
        assertEquals("ERROR: governance_token_missing_or_reused", reused.toText());
        assertEquals(1, starts.get());
    }

    @Test
    void legacyCCompileFailsClosedBeforeCreatingDirectories(@TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        CompilerBridge bridge = bridge(tempDir, starts, List.of());

        CompilerBridge.CompilationResult result = bridge.compile(
                "int main(void) { return 0; }", "c");

        assertFalse(result.success());
        assertEquals("jit_compile_requires_governed_executor", result.errorMessage());
        assertEquals(0, starts.get());
        assertFalse(Files.exists(tempDir.resolve("src")));
        assertFalse(Files.exists(tempDir.resolve("out")));
    }

    @Test
    void governedCCompileUsesFixedArgvAndConsumesTokenOnce(@TempDir Path tempDir) {
        List<List<String>> commands = new ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        CompilerBridge bridge = cBridge(tempDir, starts, commands);
        CompileInput input = new CompileInput("int main(void) { return 0; }", "c");
        Tool<CompileInput> tool = compileTool(bridge);
        ActionEnvelope action = cAction(input);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input, new ToolContext(action.agentId(), null,
                        tempDir.toString()), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, starts.get());
        assertEquals(List.of("clang", "--target=wasm32-wasi",
                "--sysroot=/opt/wasi-sysroot", "-O2", "-o",
                tempDir.resolve("out").resolve("jit-1").resolve("agent_generated.wasm").toString(),
                tempDir.resolve("src").resolve("jit-1").resolve("agent_generated.c").toString(),
                "-lwasi-emulated-signal"), commands.getFirst());

        ToolOutput reused = tool.call(input,
                new ToolContext(action.agentId(), null, tempDir.toString())
                        .withGovernedExecutionToken(capturedToken));
        assertFalse(reused.success());
        assertEquals("ERROR: governance_token_missing_or_reused", reused.toText());
        assertEquals(1, starts.get());
    }

    @Test
    void legacyRustCompileFailsClosedBeforeCreatingDirectories(@TempDir Path tempDir) {
        AtomicInteger starts = new AtomicInteger();
        CompilerBridge bridge = bridge(tempDir, starts, List.of());

        CompilerBridge.CompilationResult result = bridge.compile(
                "fn main() { println!(\"ok\"); }", "rust");

        assertFalse(result.success());
        assertEquals("jit_compile_requires_governed_executor", result.errorMessage());
        assertEquals(0, starts.get());
        assertFalse(Files.exists(tempDir.resolve("src")));
        assertFalse(Files.exists(tempDir.resolve("out")));
    }

    @Test
    void governedRustCompileUsesFixedArgvAndConsumesTokenOnce(@TempDir Path tempDir) {
        List<List<String>> commands = new ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        CompilerBridge bridge = rustBridge(tempDir, starts, commands);
        CompileInput input = new CompileInput("fn main() { println!(\"ok\"); }", "rust");
        Tool<CompileInput> tool = compileTool(bridge);
        ActionEnvelope action = rustAction(input);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input, new ToolContext(action.agentId(), null,
                        tempDir.toString()), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, starts.get());
        assertEquals(List.of("rustc", "--target=wasm32-wasi", "-O", "-o",
                tempDir.resolve("out").resolve("jit-1").resolve("agent_generated.wasm").toString(),
                tempDir.resolve("src").resolve("jit-1").resolve("agent_generated.rs").toString()),
                commands.getFirst());

        ToolOutput reused = tool.call(input,
                new ToolContext(action.agentId(), null, tempDir.toString())
                        .withGovernedExecutionToken(capturedToken));
        assertFalse(reused.success());
        assertEquals("ERROR: governance_token_missing_or_reused", reused.toText());
        assertEquals(1, starts.get());
    }

    @Test
    void durableReplayPreservesCanonicalReferencesAndSkipsJavacAfterRestart(@TempDir Path tempDir)
            throws Exception {
        List<List<String>> firstCommands = new ArrayList<>();
        AtomicInteger firstStarts = new AtomicInteger();
        CompilerBridge firstBridge = bridge(tempDir, firstStarts, firstCommands);
        CompileInput input = new CompileInput("public class DurableCompile {}", "java");
        ActionEnvelope action = action(input);
        Path databasePath = tempDir.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, compileTool(firstBridge), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstStarts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-compiler"), new StableId("run-compiler"),
                "action-compiler").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-compiler", stored.organizationId().value());
        assertEquals("run-compiler", stored.runId().value());
        assertEquals("node-compiler", stored.nodeRunId().value());
        assertEquals("agent-compiler", stored.agentInstanceId().value());
        assertEquals("executor-compiler", stored.executorId().value());
        assertEquals("delegation-compiler", stored.delegationId().value());
        assertEquals("policy-compiler", stored.policyDecisionId().value());
        assertEquals("approval-compiler", stored.approvalId().value());
        assertNotNull(stored.resultRef());

        AtomicInteger restartedStarts = new AtomicInteger();
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, compileTool(bridge(tempDir, restartedStarts, new ArrayList<>())), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(0, restartedStarts.get(), "completed javac action must not relaunch after restart");
    }

    @Test
    void durableReplayPreservesCanonicalReferencesAndSkipsClangAfterRestart(@TempDir Path tempDir)
            throws Exception {
        List<List<String>> firstCommands = new ArrayList<>();
        AtomicInteger firstStarts = new AtomicInteger();
        CompilerBridge firstBridge = cBridge(tempDir, firstStarts, firstCommands);
        CompileInput input = new CompileInput("int main(void) { return 0; }", "c");
        ActionEnvelope action = cAction(input);
        Path databasePath = tempDir.resolve("control-c.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, compileTool(firstBridge), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstStarts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-compiler"), new StableId("run-compiler"),
                "action-compiler-c").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-compiler", stored.organizationId().value());
        assertEquals("run-compiler", stored.runId().value());
        assertEquals("node-compiler", stored.nodeRunId().value());
        assertEquals("agent-compiler", stored.agentInstanceId().value());
        assertEquals("executor-compiler", stored.executorId().value());
        assertEquals("delegation-compiler", stored.delegationId().value());
        assertEquals("policy-compiler", stored.policyDecisionId().value());
        assertEquals("approval-compiler", stored.approvalId().value());
        assertNotNull(stored.resultRef());

        AtomicInteger restartedStarts = new AtomicInteger();
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, compileTool(cBridge(tempDir, restartedStarts, new ArrayList<>())), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(0, restartedStarts.get(), "completed clang action must not relaunch after restart");
    }

    @Test
    void durableReplayPreservesCanonicalReferencesAndSkipsRustcAfterRestart(@TempDir Path tempDir)
            throws Exception {
        List<List<String>> firstCommands = new ArrayList<>();
        AtomicInteger firstStarts = new AtomicInteger();
        CompilerBridge firstBridge = rustBridge(tempDir, firstStarts, firstCommands);
        CompileInput input = new CompileInput("fn main() { println!(\"ok\"); }", "rust");
        ActionEnvelope action = rustAction(input);
        Path databasePath = tempDir.resolve("control-rust.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, compileTool(firstBridge), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, firstStarts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-compiler"), new StableId("run-compiler"),
                "action-compiler-rust").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-compiler", stored.organizationId().value());
        assertEquals("run-compiler", stored.runId().value());
        assertEquals("node-compiler", stored.nodeRunId().value());
        assertEquals("agent-compiler", stored.agentInstanceId().value());
        assertEquals("executor-compiler", stored.executorId().value());
        assertEquals("delegation-compiler", stored.delegationId().value());
        assertEquals("policy-compiler", stored.policyDecisionId().value());
        assertEquals("approval-compiler", stored.approvalId().value());
        assertNotNull(stored.resultRef());

        AtomicInteger restartedStarts = new AtomicInteger();
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, compileTool(rustBridge(tempDir, restartedStarts, new ArrayList<>())), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(0, restartedStarts.get(), "completed rustc action must not relaunch after restart");
    }

    private static CompilerBridge bridge(Path tempDir, AtomicInteger starts,
                                         List<List<String>> commands) {
        return new CompilerBridge(tempDir.resolve("src"), tempDir.resolve("out"), command -> {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            Path outputDirectory = Path.of(command.get(2));
            Files.createDirectories(outputDirectory);
            String sourceFile = command.get(3);
            String className = Path.of(sourceFile).getFileName().toString()
                    .replaceFirst("\\.java$", "");
            Files.write(outputDirectory.resolve(className + ".class"),
                    new byte[]{0x01, 0x02, 0x03});
            return new FinishedProcess("javac fixture", 0);
        });
    }

    private static CompilerBridge cBridge(Path tempDir, AtomicInteger starts,
                                          List<List<String>> commands) {
        return new CompilerBridge(tempDir.resolve("src"), tempDir.resolve("out"), command -> {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            Path wasmFile = Path.of(command.get(5));
            Files.createDirectories(wasmFile.getParent());
            Files.write(wasmFile, new byte[]{0x00, 0x61, 0x73, 0x6d});
            return new FinishedProcess("clang fixture", 0);
        });
    }

    private static CompilerBridge rustBridge(Path tempDir, AtomicInteger starts,
                                             List<List<String>> commands) {
        return new CompilerBridge(tempDir.resolve("src"), tempDir.resolve("out"), command -> {
            starts.incrementAndGet();
            commands.add(List.copyOf(command));
            Path wasmFile = Path.of(command.get(4));
            Files.createDirectories(wasmFile.getParent());
            Files.write(wasmFile, new byte[]{0x00, 0x61, 0x73, 0x6d});
            return new FinishedProcess("rustc fixture", 0);
        });
    }

    private static Tool<CompileInput> compileTool(CompilerBridge bridge) {
        return new Tool<>() {
            @Override public String name() { return "jit_compile"; }
            @Override public String description() { return "offline governed Java compiler fixture"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public boolean readOnly() { return false; }

            @Override
            public ToolOutput call(CompileInput input, ToolContext context) {
                capturedToken = context == null ? null : context.governedExecutionToken();
                CompilerBridge.CompilationResult result = switch (input.language().toLowerCase()) {
                    case "c" -> bridge.compileCGoverned(
                            input.sourceCode(), input.language(), capturedToken);
                    case "rust" -> bridge.compileRustGoverned(
                            input.sourceCode(), input.language(), capturedToken);
                    default -> bridge.compileGoverned(
                            input.sourceCode(), input.language(), capturedToken);
                };
                if (!result.success()) return ToolOutput.fail(result.errorMessage());
                return ToolOutput.ok("compiled:" + result.compileId());
            }
        };
    }

    private static ActionEnvelope action(CompileInput input) {
        return actionFor(input, "jit://java", "action-compiler", "key-compiler");
    }

    private static ActionEnvelope cAction(CompileInput input) {
        return actionFor(input, "jit://c", "action-compiler-c", "key-compiler-c");
    }

    private static ActionEnvelope rustAction(CompileInput input) {
        return actionFor(input, "jit://rust", "action-compiler-rust", "key-compiler-rust");
    }

    private static ActionEnvelope actionFor(CompileInput input, String target,
                                            String actionId, String idempotencyKey) {
        return ActionEnvelope.forTool(
                "org-compiler", "workflow-compiler", "run-compiler", "trace-compiler",
                "agent-compiler", null, "delegation-compiler", "node-compiler", 1,
                "jit_compile", "execute", target, input.toJson(),
                actionId, idempotencyKey, "executor-compiler",
                "policy-compiler", "approval-compiler");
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

    private static com.ouisani.aios.core.action.GovernedExecutionToken capturedToken;

    private record CompileInput(String sourceCode, String language) implements ToolInput {
        @Override
        public String toJson() {
            return "{\"sourceCode\":\"" + sourceCode.replace("\\", "\\\\")
                    .replace("\"", "\\\"").replace("\n", "\\n")
                    + "\",\"language\":\"" + language + "\"}";
        }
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
        @Override public long pid() { return 5656L; }
    }
}
