package com.ouisani.aios.core.remote;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Map;

import com.ouisani.aios.core.remote.CommandRunner.CommandResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RemoteSkillExecutorAdapter} 单元测试 — 验证 implements {@link com.ouisani.aios.core.skill.SkillChain.SkillExecutor}
 * 的 fail-closed 兼容逻辑：未携带 canonical governed token 时不触达
 * CommandRunner；失败仍返回空串、unknown type 仍在装配期 fail-fast。
 */
class RemoteSkillExecutorAdapterTest {

    /**
     * 复合 runner 保留可观测的调用记录；legacy adapter 不应触达它。
     */
    private static final class CompositeRunner implements CommandRunner {
        List<String> lastCommand;
        File lastWorkingDir;
        long lastTimeout;
        CommandResult sshResult = CommandResult.ok("ssh-out");
        CommandResult modalResult = CommandResult.ok("line1\nmodal-out");
        String slurmSacctResponse = "COMPLETED";
        String slurmCatOutResponse = "slurm-out";

        @Override
        public CommandResult run(List<String> command, Map<String, String> env,
                                  File workingDir, long timeoutSeconds) {
            lastCommand = new java.util.ArrayList<>(command);
            lastWorkingDir = workingDir;
            lastTimeout = timeoutSeconds;
            if (command.isEmpty()) return CommandResult.fail(-1, "empty");

            return switch (command.get(0)) {
                case "ssh"   -> sshResult;
                case "modal" -> modalResult;
                case "sbatch" -> CommandResult.ok("12345\n");
                case "scancel" -> CommandResult.ok("");
                case "sh" -> {
                    String shell = command.size() >= 3 ? command.get(2) : "";
                    if (shell.contains("sacct")) yield CommandResult.ok(slurmSacctResponse + "\n");
                    if (shell.contains("cat slurm-") && shell.contains(".out")) yield CommandResult.ok(slurmCatOutResponse);
                    if (shell.contains("cat slurm-") && shell.contains(".err")) yield CommandResult.ok("");
                    if (shell.contains("rm -f slurm-")) yield CommandResult.ok("");
                    yield CommandResult.ok("");
                }
                default -> CommandResult.ok("default");
            };
        }
    }

    private CompositeRunner runner;

    @BeforeEach
    void setUp() {
        runner = new CompositeRunner();
    }

    // ── ssh type ──

    @Test
    @DisplayName("ssh type + 未治理调用 → 拒绝且不触达 runner")
    void sshType_withoutGovernedContext_failsClosed() {
        runner.sshResult = CommandResult.ok("ssh-result-stdout");
        RemoteSkillExecutorAdapter adapter = new RemoteSkillExecutorAdapter(
                "ssh", RemoteExecutorConfig.ssh("host", "user", "/key"), runner);

        String out = adapter.execute("agent-1", "train-skill", "arg1 arg2", "/work");

        assertEquals("", out);
        assertTrue(runner.lastCommand == null,
                "legacy RemoteSkillExecutorAdapter 不能绕过 governed executor");
    }

    @Test
    @DisplayName("ssh type + 失败 → 返回空串（让 SkillChain 判 FAILED）")
    void sshType_failure_returnsEmptyString() {
        runner.sshResult = new CommandRunner.CommandResult(127, "", "command not found", false);
        RemoteSkillExecutorAdapter adapter = new RemoteSkillExecutorAdapter(
                "ssh", RemoteExecutorConfig.ssh("host", "user", "/key"), runner);

        String out = adapter.execute("agent-1", "missing-skill", "", "/work");

        assertEquals("", out, "failure should return empty string");
    }

    // ── modal type ──

    @Test
    @DisplayName("modal type + 未治理调用 → 拒绝且不触达 runner")
    void modalType_withoutGovernedContext_failsClosed() {
        runner.modalResult = CommandResult.ok("log line\nmodal-final-result");
        RemoteSkillExecutorAdapter adapter = new RemoteSkillExecutorAdapter(
                "modal", RemoteExecutorConfig.modal("/app.py", "train"), runner);

        String out = adapter.execute("agent-1", "modal-skill", "", null);

        assertEquals("", out);
        assertTrue(runner.lastCommand == null,
                "legacy RemoteSkillExecutorAdapter 不能绕过 governed executor");
    }

    // ── slurm type ──
    // SlurmExecutor 的完整生命周期已在 SlurmExecutorTest 中验证；
    // adapter 只做 delegate，此处不重复跑 5s+ 轮询。

    // ── 命令拼接 + workingDir 透传 ──

    @Test
    @DisplayName("未治理 legacy 调用不拼接或发送远程命令")
    void commandConcatenation_isBlockedBeforeRunner() {
        RemoteSkillExecutorAdapter adapter = new RemoteSkillExecutorAdapter(
                "ssh", RemoteExecutorConfig.ssh("host", "user", "/key"), runner);

        adapter.execute("agent-1", "skill-name", "arg1 arg2", "/explicit/wd");

        assertTrue(runner.lastCommand == null,
                "未治理入口必须在命令构造和发送前拒绝");
    }

    // ── unknown type ──

    @Test
    @DisplayName("unknown type → 构造器抛 IllegalArgumentException（fail-fast）")
    void unknownType_throwsIllegalArgumentException() {
        RemoteExecutorConfig cfg = RemoteExecutorConfig.ssh("host", "user", "/key");

        assertThrows(IllegalArgumentException.class,
                () -> new RemoteSkillExecutorAdapter("k8s", cfg, runner),
                "unknown type should fail-fast in constructor");
    }
}
