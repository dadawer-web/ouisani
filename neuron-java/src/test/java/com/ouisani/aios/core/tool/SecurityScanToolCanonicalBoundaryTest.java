package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.permission.PermissionChecker;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Process-leaf boundary tests for the experimental security scanner.
 * No Docker process, network, model, or real target is touched.
 */
class SecurityScanToolCanonicalBoundaryTest {

    @Test
    void directCallFailsClosedBeforeProcessBuilder() {
        AtomicInteger starts = new AtomicInteger();
        SecurityScanTool tool = new SecurityScanTool(command -> {
            starts.incrementAndGet();
            return new FinishedProcess("must-not-run", 0);
        });

        ToolOutput result = tool.call(
                new SecurityScanTool.Input("nmap", "127.0.0.1", "", 1),
                new ToolContext("security-auditor", null, "/tmp"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("security_scan_requires_governed_executor"));
        assertEquals(0, starts.get(), "裸工具调用不得触达 Process starter");
    }

    @Test
    void governedCallUsesOnlyInjectedProcessStarter() {
        AtomicInteger starts = new AtomicInteger();
        SecurityScanTool tool = new SecurityScanTool(command -> {
            starts.incrementAndGet();
            assertEquals(List.of("docker", "exec", "aios_hackingtool", "bash", "-c",
                    "nmap 127.0.0.1"), command);
            return new FinishedProcess("scan-fixture", 0);
        });
        SecurityScanTool.Input input = new SecurityScanTool.Input("nmap", "127.0.0.1", "", 1);
        ActionEnvelope envelope = envelope(input);

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(envelope, tool, input, context(envelope), allowingChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, starts.get());
        assertTrue(result.output().toText().contains("scan-fixture"));
    }

    @Test
    void durableReplayKeepsCanonicalContextAndDoesNotRestartProcess() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-security-scan-");
        try {
            AtomicInteger starts = new AtomicInteger();
            SecurityScanTool tool = new SecurityScanTool(command -> {
                starts.incrementAndGet();
                return new FinishedProcess("durable-scan", 0);
            });
            SecurityScanTool.Input input = new SecurityScanTool.Input("nmap", "127.0.0.1", "", 1);
            ActionEnvelope envelope = envelope(input);
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
            ActionLedgerRepository ledger = new ActionLedgerRepository(database);

            GovernedToolExecutor first = new GovernedToolExecutor(ActionGate.instance(), ledger);
            GovernedToolExecutor.ExecutionResult executed = first.execute(
                    envelope, tool, input, context(envelope), allowingChecker());
            assertTrue(executed.success());

            var stored = ledger.findByActionId(new StableId("org-security-scan"),
                    new StableId("run-security-scan"), "action-security-scan").orElseThrow();
            assertEquals(ActionLedgerState.COMPLETED, stored.state());
            assertEquals("org-security-scan", stored.organizationId().value());
            assertEquals("run-security-scan", stored.runId().value());
            assertEquals("agent-security-scan", stored.agentInstanceId().value());
            assertEquals("executor-security-scan", stored.executorId().value());
            assertEquals("delegation-security-scan", stored.delegationId().value());
            assertEquals("policy-security-scan", stored.policyDecisionId().value());
            assertEquals("approval-security-scan", stored.approvalId().value());
            assertNotNull(stored.resultRef(), "结果必须保留不可变反查引用");

            GovernedToolExecutor restarted = new GovernedToolExecutor(
                    ActionGate.instance(), new ActionLedgerRepository(database));
            GovernedToolExecutor.ExecutionResult replay = restarted.execute(
                    envelope, tool, input, context(envelope), allowingChecker());
            assertTrue(replay.success());
            assertTrue(replay.duplicate());
            assertFalse(replay.executed());
            assertEquals(1, starts.get(), "重启后的已完成扫描不得再次启动 Docker");
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void governedFacadeInstallsOpaqueTokenOnlyAfterGate() {
        AtomicReference<GovernedExecutionToken> captured = new AtomicReference<>();
        Tool<ToolInput> probe = new Tool<>() {
            @Override public String name() { return "security-scan-probe"; }
            @Override public String description() { return "probe"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                captured.set(context.governedExecutionToken());
                return ToolOutput.ok("probe-ok");
            }
            @Override public boolean readOnly() { return true; }
        };
        ToolInput input = () -> "{}";
        ActionEnvelope envelope = ActionEnvelope.forTool(
                "org-security-scan", "workflow-security-scan", "run-security-scan",
                "trace-security-scan", "agent-security-scan", null, null,
                "node-security-scan", 1, probe.name(), "read", "local", input.toJson());

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(envelope, probe, input,
                        new ToolContext("agent-security-scan", null, "/tmp"),
                        new PermissionChecker());

        assertTrue(result.success());
        GovernedExecutionToken token = captured.get();
        assertNotNull(token);
        assertTrue(token.matches(envelope));
        assertTrue(token.consume(), "the first leaf use must be accepted");
        assertFalse(token.consume(), "a captured leaf token must not be reusable");
    }

    private static ActionEnvelope envelope(SecurityScanTool.Input input) {
        return ActionEnvelope.forTool(
                "org-security-scan", "workflow-security-scan", "run-security-scan",
                "trace-security-scan", "agent-security-scan", null,
                "delegation-security-scan", "node-security-scan", 1,
                "security_scan", "execute", "127.0.0.1", input.toJson(),
                "action-security-scan", "key-security-scan", "executor-security-scan",
                "policy-security-scan", "approval-security-scan");
    }

    private static ToolContext context(ActionEnvelope envelope) {
        return new ToolContext(envelope.agentId(), null, "/tmp");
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

    private static final class FinishedProcess extends Process {
        private final InputStream output;
        private final int exitCode;

        private FinishedProcess(String output, int exitCode) {
            this.output = new ByteArrayInputStream(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
    }
}
