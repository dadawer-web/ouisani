package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DefaultCommandRunner} 契约测试 — 通过固定 {@link GovernedCommandTool}
 * 跑真实进程验证 ProcessBuilder 封装正确。
 * <p>
 * 用 {@code echo}/{@code exit}/{@code sleep} 等跨平台 shell 内建命令
 * （Linux/macOS 通用；CI 默认 Linux）。
 */
class CommandRunnerContractTest {

    private final DefaultCommandRunner runner = DefaultCommandRunner.INSTANCE;
    private final AtomicInteger actionSequence = new AtomicInteger();

    @Test
    @DisplayName("echo hello → exit 0, stdout 含 hello")
    void echoReturnsZeroExitAndStdout() {
        CommandRunner.CommandResult r = run(
                List.of("sh", "-c", "echo hello"),
                null, null, 5);

        assertEquals(0, r.exitCode());
        assertTrue(r.stdout().contains("hello"), "stdout should contain 'hello'");
        assertFalse(r.timedOut());
    }

    @Test
    @DisplayName("exit 3 → 非零退出码")
    void nonZeroExitCodeReturned() {
        CommandRunner.CommandResult r = run(
                List.of("sh", "-c", "exit 3"),
                null, null, 5);

        assertEquals(3, r.exitCode());
        assertFalse(r.timedOut());
    }

    @Test
    @DisplayName("sleep 5 超时（timeoutSeconds=1）→ timedOut=true, exitCode=-1")
    void sleepTimesOut() {
        CommandRunner.CommandResult r = run(
                List.of("sh", "-c", "sleep 5"),
                null, null, 1);

        assertTrue(r.timedOut(), "should be marked timed out");
        assertEquals(-1, r.exitCode());
    }

    @Test
    @DisplayName("env 注入：子进程能读到 MY_VAR=hello")
    void envVarsPropagatedToChild() {
        CommandRunner.CommandResult r = run(
                List.of("sh", "-c", "echo $MY_VAR"),
                java.util.Map.of("MY_VAR", "injected-value"),
                null, 5);

        assertEquals(0, r.exitCode());
        assertTrue(r.stdout().contains("injected-value"),
                "env var should propagate: " + r.stdout());
    }

    @Test
    @DisplayName("空命令 → exitCode=-1, stderr 非空")
    void emptyCommandReturnsError() {
        CommandRunner.CommandResult r = run(
                List.of(), null, null, 5);

        assertEquals(-1, r.exitCode());
        assertFalse(r.stderr().isEmpty());
    }

    @Test
    @DisplayName("stdout 超长 → 不抛异常，正常返回（截断由上层负责）")
    void largeStdoutHandledGracefully() {
        CommandRunner.CommandResult r = run(
                List.of("sh", "-c", "for i in $(seq 1 1000); do echo line$i; done"),
                null, null, 10);

        assertEquals(0, r.exitCode());
        assertTrue(r.stdout().contains("line1000"));
    }

    private CommandRunner.CommandResult run(List<String> command, Map<String, String> env,
                                            String workingDir, long timeoutSeconds) {
        GovernedCommandTool.Input input = new GovernedCommandTool.Input(
                command, env, workingDir, timeoutSeconds);
        String suffix = Integer.toString(actionSequence.incrementAndGet());
        ActionEnvelope action = ActionEnvelope.forTool(
                "org-command-contract", "workflow-command-contract", "run-command-contract",
                "trace-command-contract-" + suffix, "agent-command-contract", null,
                "delegation-command-contract", "node-command-contract", 1,
                "remote_command", "execute", "local://command", input.toJson(),
                "action-command-contract-" + suffix, "key-command-contract-" + suffix,
                "executor-command-contract", "policy-command-contract", "approval-command-contract");
        GovernedToolExecutor.ExecutionResult execution = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, new GovernedCommandTool(runner), input,
                        new ToolContext(action.agentId(), null, workingDir), allowingChecker());
        assertTrue(execution.output() instanceof GovernedCommandTool.Output,
                "governed command must return its structured command result");
        return ((GovernedCommandTool.Output) execution.output()).result();
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    com.ouisani.aios.core.tool.Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("contract fixture", "test");
            }
        };
    }
}
