package com.ouisani.aios.operator.tools;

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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Caller-level proof that AstRewriteTool cannot bypass the governed runner. */
class AstRewriteToolCanonicalBoundaryTest {

    @Test
    void rawCallerFailsClosedBeforeReplacement(@TempDir Path directory) throws Exception {
        Path source = Files.writeString(directory.resolve("Fixture.java"), "class Fixture {}\n");
        AtomicInteger replacements = new AtomicInteger();
        AstRewriteTool tool = new AstRewriteTool((path, pattern, rewrite, language, token) ->
                replacements.incrementAndGet());

        ToolOutput result = tool.call(new AstRewriteTool.Input(
                source.toString(), "class $C {}", "class $C { int x; }", "java"),
                new ToolContext("agent-ast-rewrite", null, directory.toString()));

        assertFalse(result.success());
        assertTrue(result.toText().contains("ast_rewrite_requires_governed_executor"));
        assertEquals(0, replacements.get());
    }

    @Test
    void governedCallerConsumesTokenOnce(@TempDir Path directory) throws Exception {
        Path source = Files.writeString(directory.resolve("Fixture.java"), "class Fixture {}\n");
        AtomicInteger replacements = new AtomicInteger();
        AtomicReference<GovernedExecutionToken> captured = new AtomicReference<>();
        AstRewriteTool tool = governedTool(replacements, captured);
        AstRewriteTool.Input input = input(source.toString());
        ActionEnvelope action = envelope(input);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input,
                        new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());

        assertTrue(result.success());
        assertEquals(1, replacements.get());
        ToolOutput reused = tool.call(input, new ToolContext(action.agentId(), null, directory.toString())
                .withGovernedExecutionToken(captured.get()));
        assertFalse(reused.success());
        assertTrue(reused.toText().contains("governance_token_missing_or_reused"));
        assertEquals(1, replacements.get());
    }

    @Test
    void durableReplayRetainsCanonicalReferencesAndSkipsCaller(@TempDir Path directory)
            throws Exception {
        Path source = Files.writeString(directory.resolve("Fixture.java"), "class Fixture {}\n");
        AstRewriteTool.Input input = input(source.toString());
        ActionEnvelope action = envelope(input);
        AtomicInteger replacements = new AtomicInteger();
        Path databasePath = directory.resolve("control.db");
        ActionLedgerRepository firstLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));

        GovernedToolExecutor.ExecutionResult first = new GovernedToolExecutor(
                ActionGate.instance(), firstLedger).execute(
                        action, governedTool(replacements, new AtomicReference<>()), input,
                        new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());

        assertTrue(first.success());
        assertEquals(1, replacements.get());
        var stored = firstLedger.findByActionId(
                new StableId("org-ast-rewrite-caller"), new StableId("run-ast-rewrite-caller"),
                "action-ast-rewrite-caller").orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, stored.state());
        assertEquals("org-ast-rewrite-caller", stored.organizationId().value());
        assertEquals("run-ast-rewrite-caller", stored.runId().value());
        assertEquals("node-ast-rewrite-caller", stored.nodeRunId().value());
        assertEquals("agent-ast-rewrite-caller", stored.agentInstanceId().value());
        assertEquals("executor-ast-rewrite-caller", stored.executorId().value());
        assertEquals("delegation-ast-rewrite-caller", stored.delegationId().value());
        assertEquals("policy-ast-rewrite-caller", stored.policyDecisionId().value());
        assertEquals("approval-ast-rewrite-caller", stored.approvalId().value());
        assertNotNull(stored.resultRef());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(databasePath)));
        GovernedToolExecutor.ExecutionResult replay = new GovernedToolExecutor(
                ActionGate.instance(), restartedLedger).execute(
                        action, governedTool(replacements, new AtomicReference<>()), input,
                        new ToolContext(action.agentId(), null, directory.toString()), allowingChecker());

        assertTrue(replay.success());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, replacements.get(), "completed rewrite must not run after restart");
    }

    private static AstRewriteTool governedTool(AtomicInteger replacements,
                                                AtomicReference<GovernedExecutionToken> captured) {
        return new AstRewriteTool((path, pattern, rewrite, language, token) -> {
            captured.set(token);
            if (token == null || !token.consume()) {
                throw new RuntimeException("governance_token_missing_or_reused");
            }
            replacements.incrementAndGet();
        });
    }

    private static AstRewriteTool.Input input(String path) {
        return new AstRewriteTool.Input(path, "class $C {}", "class $C { int x; }", "java");
    }

    private static ActionEnvelope envelope(AstRewriteTool.Input input) {
        return ActionEnvelope.forTool(
                "org-ast-rewrite-caller", "workflow-ast-rewrite-caller", "run-ast-rewrite-caller",
                "trace-ast-rewrite-caller", "agent-ast-rewrite-caller", null,
                "delegation-ast-rewrite-caller", "node-ast-rewrite-caller", 1,
                "ast_rewrite", "execute", "file://Fixture.java", input.toJson(),
                "action-ast-rewrite-caller", "key-ast-rewrite-caller", "executor-ast-rewrite-caller",
                "policy-ast-rewrite-caller", "approval-ast-rewrite-caller");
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
}
