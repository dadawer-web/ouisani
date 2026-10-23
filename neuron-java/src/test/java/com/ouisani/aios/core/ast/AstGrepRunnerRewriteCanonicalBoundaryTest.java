package com.ouisani.aios.core.ast;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline boundary proof for the AST rewrite Process leaf.  The real runner,
 * governed facade, durable Action Ledger, and reverse identity references are
 * exercised while the native process is replaced by a deterministic fixture.
 */
class AstGrepRunnerRewriteCanonicalBoundaryTest {

    @Test
    void rawRewriteEntriesFailClosedBeforeStartingAProcess() {
        assertThrows(RuntimeException.class,
                () -> AstGrepRunner.replace("Fixture.java", "class $C {}", "class $C {}"));
        assertThrows(RuntimeException.class,
                () -> AstGrepRunner.replace("Fixture.java", "class $C {}", "class $C {}", "java"));
    }

    @Test
    void governedRewriteUsesFixedArgvAndOneShotToken() {
        List<List<String>> commands = new ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        RewriteInput input = new RewriteInput("Fixture.java", "class $C {}", "class $C { int x; }", "java");
        Tool<RewriteInput> tool = runnerTool(commands, starts);
        ActionEnvelope action = envelope(input);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input, new ToolContext(action.agentId(), null, ""), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(2, starts.get(), "one availability probe and one rewrite process are expected");
        assertEquals(List.of("sg", "--version"), commands.get(0));
        assertEquals(List.of("sg", "run", "-p", "class $C {}", "-r", "class $C { int x; }",
                "-l", "java", "--update-all", "Fixture.java"), commands.get(1));

        ToolOutput reused = tool.call(input,
                new ToolContext(action.agentId(), null, "")
                        .withGovernedExecutionToken(capturedToken));
        assertFalse(reused.success());
        assertTrue(reused.toText().contains("governance_token_missing_or_reused"));
        assertEquals(2, starts.get(), "a consumed token cannot start a second rewrite");
    }

    @Test
    void durableReplayPreservesIdentityReferencesAndSkipsRewriteAfterRestart(@TempDir Path directory)
            throws Exception {
        List<List<String>> commands = new ArrayList<>();
        AtomicInteger starts = new AtomicInteger();
        RewriteInput input = new RewriteInput("Fixture.java", "class $C {}", "class $C { int x; }", "java");
        ActionEnvelope action = envelope(input);
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, runnerTool(commands, starts), input,
                        new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(2, starts.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-ast-rewrite"), new StableId("run-ast-rewrite"),
                "action-ast-rewrite").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-ast-rewrite", stored.organizationId().value());
        assertEquals("run-ast-rewrite", stored.runId().value());
        assertEquals("node-ast-rewrite", stored.nodeRunId().value());
        assertEquals("agent-ast-rewrite", stored.agentInstanceId().value());
        assertEquals("executor-ast-rewrite", stored.executorId().value());
        assertEquals("delegation-ast-rewrite", stored.delegationId().value());
        assertEquals("policy-ast-rewrite", stored.policyDecisionId().value());
        assertEquals("approval-ast-rewrite", stored.approvalId().value());
        assertNotNull(stored.resultRef());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, runnerTool(commands, starts), input,
                        new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(2, starts.get(), "completed rewrite must not relaunch after restart");
    }

    private static Tool<RewriteInput> runnerTool(List<List<String>> commands, AtomicInteger starts) {
        return new Tool<>() {
            @Override public String name() { return "ast_rewrite"; }
            @Override public String description() { return "offline governed AST rewrite fixture"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public boolean readOnly() { return false; }

            @Override
            public ToolOutput call(RewriteInput input, ToolContext context) {
                try {
                    capturedToken = context.governedExecutionToken();
                    AstGrepRunner.replace(input.filePath(), input.pattern(), input.rewrite(), input.language(),
                            context.governedExecutionToken(), command -> {
                                starts.incrementAndGet();
                                commands.add(List.copyOf(command));
                                return new FinishedProcess(command.get(1).equals("--version")
                                        ? "sg 0.1.0" : "rewrite complete");
                            });
                    return ToolOutput.ok("rewrite applied");
                } catch (RuntimeException failure) {
                    return ToolOutput.fail(failure.getMessage() == null
                            ? "rewrite_failed" : failure.getMessage());
                }
            }
        };
    }

    private static ActionEnvelope envelope(RewriteInput input) {
        return ActionEnvelope.forTool(
                "org-ast-rewrite", "workflow-ast-rewrite", "run-ast-rewrite",
                "trace-ast-rewrite", "agent-ast-rewrite", null,
                "delegation-ast-rewrite", "node-ast-rewrite", 1,
                "ast_rewrite", "execute", "file://Fixture.java", input.toJson(),
                "action-ast-rewrite", "key-ast-rewrite", "executor-ast-rewrite",
                "policy-ast-rewrite", "approval-ast-rewrite");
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

    private static GovernedExecutionToken capturedToken;

    private record RewriteInput(String filePath, String pattern, String rewrite, String language)
            implements ToolInput {
        @Override
        public String toJson() {
            return "{\"path\":\"" + filePath + "\",\"pattern\":\""
                    + pattern + "\",\"rewrite\":\"" + rewrite
                    + "\",\"language\":\"" + language + "\"}";
        }
    }

    private static final class FinishedProcess extends Process {
        private final InputStream output;

        private FinishedProcess(String output) {
            this.output = new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { }
        @Override public Process destroyForcibly() { return this; }
        @Override public boolean isAlive() { return false; }
        @Override public long pid() { return 4545L; }
    }
}
