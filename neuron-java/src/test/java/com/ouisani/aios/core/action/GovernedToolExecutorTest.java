package com.ouisani.aios.core.action;

import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.SafetyCheckResult;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Regression tests for the single QueryEngine tool execution boundary. */
class GovernedToolExecutorTest {

    private static final ToolContext CONTEXT = new ToolContext("agent-p0-05", null, "/tmp");

    private static ToolInput input(String json) {
        return () -> json;
    }

    private static ActionEnvelope envelope(String toolName, String actionType, String parameters) {
        return ActionEnvelope.forTool(
                "tenant-p0-05", "workflow-p0-05", "run-p0-05", "trace-p0-05",
                "agent-p0-05", null, null, "node-p0-05", 1,
                toolName, actionType, "/tmp/p0-05", parameters);
    }

    private static Tool<ToolInput> readTool(AtomicInteger calls) {
        return new Tool<>() {
            @Override public String name() { return "p0_05_read"; }
            @Override public String description() { return "test read"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return ToolOutput.ok("read-ok");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    @Test
    void legalExecutionCallsLeafOnceAndRecordsSuccess() {
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = readTool(calls);
        ToolInput input = input("{\"value\":\"a\"}");
        ActionEnvelope envelope = envelope(tool.name(), "read", input.toJson());

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(envelope, tool, input, CONTEXT, new PermissionChecker());

        assertTrue(result.success());
        assertTrue(result.executed());
        assertEquals(1, calls.get());
        assertTrue(result.durationMs() >= 0);
    }

    @Test
    void duplicateActionIdentityDoesNotProduceSecondSideEffect() {
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = readTool(calls);
        ToolInput input = input("{\"value\":\"same\"}");
        ActionEnvelope envelope = envelope(tool.name(), "read", input.toJson());
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());

        GovernedToolExecutor.ExecutionResult first = executor.execute(
                envelope, tool, input, CONTEXT, new PermissionChecker());
        GovernedToolExecutor.ExecutionResult second = executor.execute(
                envelope, tool, input, CONTEXT, new PermissionChecker());

        assertTrue(first.success());
        assertTrue(second.success());
        assertTrue(second.duplicate());
        assertEquals(1, calls.get(), "同 action identity 在本进程内不得重复产生副作用");
        assertEquals(1, executor.inProcessLedgerSize());
    }

    @Test
    void digestChangeUnderSameActionIdentityIsDenied() {
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = readTool(calls);
        AtomicReference<String> current = new AtomicReference<>("{\"value\":\"before\"}");
        ToolInput mutableInput = () -> current.get();
        ActionEnvelope envelope = envelope(tool.name(), "read", mutableInput.toJson());
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());

        GovernedToolExecutor.ExecutionResult first = executor.execute(
                envelope, tool, mutableInput, CONTEXT, new PermissionChecker());
        current.set("{\"value\":\"after\"}");
        GovernedToolExecutor.ExecutionResult changed = executor.execute(
                envelope, tool, mutableInput, CONTEXT, new PermissionChecker());

        assertTrue(first.success());
        assertFalse(changed.success());
        assertEquals("action_digest_changed", changed.errorCode());
        assertFalse(changed.executed());
        assertEquals(1, calls.get(), "digest 变化不得触发第二次工具调用");
    }

    @Test
    void approvalDeniedDoesNotReachLeaf() {
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = new Tool<>() {
            @Override public String name() { return "p0_05_approval_required"; }
            @Override public String description() { return "approval test"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return ToolOutput.ok("must-not-run");
            }
            @Override public SafetyCheckResult checkPermissionDetailed(
                    ToolInput input, ToolContext context) {
                return SafetyCheckResult.safetyAsk("approval required");
            }
        };
        ToolInput input = input("{\"command\":\"safe-test\"}");
        ActionEnvelope envelope = envelope(tool.name(), "execute", input.toJson());

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(envelope, tool, input, CONTEXT, new PermissionChecker());

        assertFalse(result.success());
        assertFalse(result.executed());
        assertTrue(result.errorCode().contains("approval"));
        assertEquals(0, calls.get(), "审批拒绝时副作用执行数必须为 0");
    }
}
