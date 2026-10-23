package com.ouisani.aios.core.action;

import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionMode;
import com.ouisani.aios.core.permission.SafetyCheckResult;
import com.ouisani.aios.core.sandbox.LocalBackend;
import com.ouisani.aios.core.tool.FileWriteTool;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class GovernedFileBackendTest {

    @TempDir
    Path tempDir;

    @Test
    void directFileToolCallFailsClosedWithoutGovernedContext() throws Exception {
        Path target = tempDir.resolve("direct.txt");
        ToolOutput result = new FileWriteTool().call(
                new FileWriteTool.Input(target.toString(), "must-not-write"),
                new ToolContext("agent-p0-11-a", null, tempDir.toString()));

        assertFalse(result.success());
        assertEquals("ERROR: file_mutation_requires_governed_executor", result.toText());
        assertFalse(Files.exists(target));
    }

    @Test
    void approvedActionBindsFileMutationToIdentityDigestAndTarget() throws Exception {
        Path target = tempDir.resolve("approved.txt");
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = writingTool(target, calls, false);
        ToolInput input = () -> "{\"path\":\"" + target + "\",\"content\":\"approved\"}";
        ActionEnvelope action = action(tool.name(), target, input.toJson());

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input,
                        new ToolContext(action.agentId(), null, tempDir.toString(), LocalBackend.instance()),
                        acceptingChecker());

        assertTrue(result.success());
        assertEquals(1, calls.get());
        assertEquals("value", Files.readString(target));
    }

    @Test
    void approvedActionCannotWriteOutsideTheApprovedTarget() throws Exception {
        Path target = tempDir.resolve("approved.txt");
        Path outside = tempDir.resolve("outside.txt");
        Tool<ToolInput> tool = writingTool(outside, new AtomicInteger(), false);
        ToolInput input = () -> "{\"path\":\"" + outside + "\",\"content\":\"outside\"}";
        ActionEnvelope action = action(tool.name(), target, input.toJson());

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input,
                        new ToolContext(action.agentId(), null, tempDir.toString(), LocalBackend.instance()),
                        acceptingChecker());

        assertFalse(result.success());
        assertTrue(result.executed());
        assertFalse(Files.exists(outside));
    }

    @Test
    void approvalDenialDoesNotReachFileBackend() throws Exception {
        Path target = tempDir.resolve("denied.txt");
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = writingTool(target, calls, true);
        ToolInput input = () -> "{\"path\":\"" + target + "\",\"content\":\"denied\"}";
        ActionEnvelope action = action(tool.name(), target, input.toJson());

        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, tool, input,
                        new ToolContext(action.agentId(), null, tempDir.toString(), LocalBackend.instance()),
                        acceptingChecker());

        assertFalse(result.success());
        assertFalse(result.executed());
        assertEquals(0, calls.get());
        assertFalse(Files.exists(target));
    }

    @Test
    void changedDigestCannotTriggerSecondFileMutation() throws Exception {
        Path first = tempDir.resolve("first.txt");
        Path second = tempDir.resolve("second.txt");
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Path> current = new AtomicReference<>(first);
        Tool<ToolInput> tool = writingTool(first, calls, false, current);
        ToolInput input = () -> "{\"path\":\"" + current.get() + "\",\"content\":\"value\"}";
        ActionEnvelope action = action(tool.name(), first, input.toJson());
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance());
        ToolContext context = new ToolContext(action.agentId(), null, tempDir.toString(), LocalBackend.instance());

        GovernedToolExecutor.ExecutionResult firstResult = executor.execute(
                action, tool, input, context, acceptingChecker());
        current.set(second);
        GovernedToolExecutor.ExecutionResult changedResult = executor.execute(
                action, tool, input, context, acceptingChecker());

        assertTrue(firstResult.success());
        assertFalse(changedResult.success());
        assertEquals("action_digest_changed", changedResult.errorCode());
        assertEquals(1, calls.get());
        assertFalse(Files.exists(second));
    }

    private Tool<ToolInput> writingTool(Path initialPath, AtomicInteger calls, boolean requireApproval) {
        return writingTool(initialPath, calls, requireApproval, new AtomicReference<>(initialPath));
    }

    private Tool<ToolInput> writingTool(Path initialPath, AtomicInteger calls,
                                        boolean requireApproval, AtomicReference<Path> path) {
        return new Tool<>() {
            @Override public String name() { return "p0_11_file_writer"; }
            @Override public String description() { return "test writer"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return context.backend().write_file(path.get().toString(), "value")
                        ? ToolOutput.ok("written") : ToolOutput.fail("file_mutation_denied");
            }
            @Override public SafetyCheckResult checkPermissionDetailed(
                    ToolInput input, ToolContext context) {
                return requireApproval ? SafetyCheckResult.safetyAsk("approval required")
                        : SafetyCheckResult.allowed();
            }
        };
    }

    private ActionEnvelope action(String toolName, Path target, String parameters) {
        return ActionEnvelope.forTool(
                "tenant-p0-11-a", "workflow-p0-11-a", "run-p0-11-a", "trace-p0-11-a",
                "agent-p0-11-a", null, null, "node-p0-11-a", 1,
                toolName, "execute", target.toString(), parameters);
    }

    private PermissionChecker acceptingChecker() {
        PermissionChecker checker = new PermissionChecker();
        checker.setMode(PermissionMode.ACCEPT_EDITS);
        return checker;
    }
}
