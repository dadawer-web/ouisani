package com.ouisani.aios.core.action;

import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Integration tests for the injected GovernedToolExecutor/SQLite ledger boundary. */
class GovernedToolExecutorDurableLedgerTest {

    private static final StableId ORG = new StableId("org-durable-executor");
    private static final StableId RUN = new StableId("run-durable-executor");
    private static final StableId NODE = new StableId("node-durable-executor");
    private static final StableId AGENT = new StableId("agent-durable-executor");
    private static final StableId EXECUTOR = new StableId("executor-durable-executor");
    private static final StableId DELEGATION = new StableId("delegation-durable-executor");
    private static final StableId POLICY = new StableId("policy-durable-executor");
    private static final ToolContext CONTEXT = new ToolContext(AGENT.value(), null, "/tmp");

    @Test
    void completedResultIsReplayedAfterNewExecutorComposition() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-executor-");
        try {
            SqliteConnectionFactory database = database(directory);
            AtomicInteger calls = new AtomicInteger();
            Tool<ToolInput> tool = tool(calls, "completed");
            ToolInput input = () -> "{\"value\":\"one\"}";
            ActionEnvelope envelope = envelope("action-replay", "key-replay", input.toJson());

            GovernedToolExecutor first = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));
            GovernedToolExecutor.ExecutionResult executed = first.execute(
                    envelope, tool, input, CONTEXT, new PermissionChecker());
            assertTrue(executed.success());
            assertTrue(executed.executed());

            GovernedToolExecutor second = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));
            GovernedToolExecutor.ExecutionResult replay = second.execute(
                    envelope, tool, input, CONTEXT, new PermissionChecker());
            assertTrue(replay.success());
            assertTrue(replay.duplicate());
            assertFalse(replay.executed());
            assertEquals(1, calls.get(), "重启后的 COMPLETED 不得再次调用真实工具");
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void sameIdempotencyKeyWithChangedDigestIsRejectedBeforeLeaf() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-digest-");
        try {
            SqliteConnectionFactory database = database(directory);
            AtomicInteger calls = new AtomicInteger();
            Tool<ToolInput> tool = tool(calls, "done");
            ToolInput firstInput = () -> "{\"value\":\"one\"}";
            ToolInput secondInput = () -> "{\"value\":\"two\"}";
            ActionEnvelope firstEnvelope = envelope("action-digest", "key-digest", firstInput.toJson());
            ActionEnvelope secondEnvelope = envelope("action-digest", "key-digest", secondInput.toJson());
            GovernedToolExecutor executor = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));

            assertTrue(executor.execute(firstEnvelope, tool, firstInput, CONTEXT,
                    new PermissionChecker()).success());
            GovernedToolExecutor.ExecutionResult conflict = executor.execute(
                    secondEnvelope, tool, secondInput, CONTEXT, new PermissionChecker());
            assertFalse(conflict.success());
            assertEquals("action_digest_conflict", conflict.errorCode());
            assertEquals(1, calls.get());
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void concurrentDurableSubmissionsHaveOneToolCall() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-race-");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            SqliteConnectionFactory database = database(directory);
            AtomicInteger calls = new AtomicInteger();
            CountDownLatch entered = new CountDownLatch(1);
            Tool<ToolInput> tool = new Tool<>() {
                @Override public String name() { return "durable-tool"; }
                @Override public String description() { return "test"; }
                @Override public String inputSchema() { return "{}"; }
                @Override public ToolOutput call(ToolInput input, ToolContext context) {
                    calls.incrementAndGet();
                    entered.countDown();
                    return ToolOutput.ok("race-ok");
                }
                @Override public boolean readOnly() { return true; }
            };
            ToolInput input = () -> "{}";
            ActionEnvelope envelope = envelope("action-race", "key-race", input.toJson());
            GovernedToolExecutor executor = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));

            var first = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    executor.execute(envelope, tool, input, CONTEXT, new PermissionChecker()), pool);
            var second = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    executor.execute(envelope, tool, input, CONTEXT, new PermissionChecker()), pool);
            entered.await();
            assertTrue(first.join().success());
            assertTrue(second.join().success());
            assertEquals(1, calls.get());
        } finally {
            pool.shutdownNow();
            deleteTree(directory);
        }
    }

    @Test
    void processRestartInDoubtNeverReexecutes() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-in-doubt-");
        try {
            SqliteConnectionFactory database = database(directory);
            ActionLedgerRepository beforeCrash = new ActionLedgerRepository(database);
            ActionEnvelope envelope = envelope("action-in-doubt", "key-in-doubt", "{}");
            ActionLedgerRepository.ClaimResult claimed = beforeCrash.claim(
                    new ActionLedgerRepository.ClaimCommand(
                            envelope.actionId(), envelope.idempotencyKey(), envelope.actionDigest(),
                            ORG, RUN, NODE, AGENT, EXECUTOR, DELEGATION, POLICY, null,
                            envelope.toolName(), envelope.toolName(), envelope.target(), 1,
                            java.time.Instant.now()));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());

            AtomicInteger calls = new AtomicInteger();
            GovernedToolExecutor afterRestart = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));
            GovernedToolExecutor.ExecutionResult result = afterRestart.execute(
                    envelope, tool(calls, "must-not-run"), () -> "{}", CONTEXT,
                    new PermissionChecker());
            assertFalse(result.success());
            assertEquals("action_in_doubt", result.errorCode());
            assertEquals(0, calls.get());
            assertEquals(ActionLedgerState.IN_DOUBT,
                    afterRestartLedger(database).find(ORG, RUN, envelope.idempotencyKey())
                            .orElseThrow().state());
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void leafExceptionProducesInDoubtInsteadOfRetryableFailure() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-exception-");
        try {
            SqliteConnectionFactory database = database(directory);
            AtomicInteger calls = new AtomicInteger();
            Tool<ToolInput> tool = new Tool<>() {
                @Override public String name() { return "durable-tool"; }
                @Override public String description() { return "test"; }
                @Override public String inputSchema() { return "{}"; }
                @Override public ToolOutput call(ToolInput input, ToolContext context) {
                    calls.incrementAndGet();
                    throw new IllegalStateException("secret=must-not-leak");
                }
                @Override public boolean readOnly() { return true; }
            };
            ToolInput input = () -> "{}";
            ActionEnvelope envelope = envelope("action-throw", "key-throw", input.toJson());
            GovernedToolExecutor executor = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));

            GovernedToolExecutor.ExecutionResult first = executor.execute(
                    envelope, tool, input, CONTEXT, new PermissionChecker());
            assertFalse(first.success());
            assertEquals("action_in_doubt", first.errorCode());
            assertEquals(1, calls.get());

            GovernedToolExecutor second = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));
            GovernedToolExecutor.ExecutionResult retry = second.execute(
                    envelope, tool, input, CONTEXT, new PermissionChecker());
            assertFalse(retry.success());
            assertEquals("action_in_doubt", retry.errorCode());
            assertEquals(1, calls.get());
        } finally {
            deleteTree(directory);
        }
    }

    private static ActionEnvelope envelope(String actionId, String idempotencyKey,
                                           String parameters) {
        return ActionEnvelope.forTool(ORG.value(), "workflow-durable", RUN.value(),
                "trace-durable", AGENT.value(), null, DELEGATION.value(), NODE.value(), 1,
                "durable-tool", "read", "/tmp/durable", parameters, actionId,
                idempotencyKey, EXECUTOR.value(), POLICY.value(), null);
    }

    private static Tool<ToolInput> tool(AtomicInteger calls, String result) {
        return new Tool<>() {
            @Override public String name() { return "durable-tool"; }
            @Override public String description() { return "test"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return ToolOutput.ok(result);
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    private static SqliteConnectionFactory database(Path directory) {
        return new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
    }

    private static ActionLedgerRepository afterRestartLedger(SqliteConnectionFactory database) {
        return new ActionLedgerRepository(database, false);
    }

    private static void deleteTree(Path directory) throws Exception {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception failure) {
                    throw new RuntimeException(failure);
                }
            });
        }
    }
}
