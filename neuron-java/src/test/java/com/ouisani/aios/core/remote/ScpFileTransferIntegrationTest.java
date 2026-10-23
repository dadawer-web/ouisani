package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScpFileTransfer} 真实集群集成测试 — env-flag-gated，默认 skip。
 * <p>
 * 启用方式：
 * <pre>
 * AIOS_R4_SCP_INTEGRATION=1
 * AIOS_R4_SSH_HOST=<远程主机>
 * AIOS_R4_SSH_USER=<用户名>
 * AIOS_R4_SSH_KEY=<私钥路径>      # 可选；缺省走 ssh-agent
 * AIOS_R4_SSH_PORT=<端口>          # 可选；缺省 22
 * </pre>
 * 验证：upload 本地临时文件 → download 回来 → 内容一致（round-trip）。
 */
@EnabledIfEnvironmentVariable(named = "AIOS_R4_SCP_INTEGRATION", matches = "1")
class ScpFileTransferIntegrationTest {

    @TempDir
    Path tempDir;

    private ScpFileTransfer transfer;
    private RemoteExecutorConfig config;
    private String remotePath;

    @BeforeEach
    void setUp() {
        String host = System.getenv("AIOS_R4_SSH_HOST");
        Assumptions.assumeTrue(host != null && !host.isBlank(),
                "AIOS_R4_SSH_HOST 未设置 — 跳过 SCP 集成测试");
        String user = System.getenv("AIOS_R4_SSH_USER");
        String key = System.getenv("AIOS_R4_SSH_KEY");
        int port = parseIntOr(System.getenv("AIOS_R4_SSH_PORT"), 22);

        transfer = new ScpFileTransfer();
        config = RemoteExecutorConfig.ssh(host, port, user, key);
        // 唯一远程路径，避免并发/历史文件干扰
        remotePath = "~/aios-scp-it-" + System.nanoTime() + ".txt";
    }

    @Test
    @DisplayName("upload → download round-trip：内容一致")
    void uploadDownload_roundtrip_preservesContent() throws Exception {
        Path localFile = tempDir.resolve("payload.txt");
        String payload = "scp-integration-payload-" + System.nanoTime();
        Files.writeString(localFile, payload);

        // upload through the same governed boundary used by production callers
        RemoteResult up = runScp(GovernedScpTool.Input.upload(
                config, localFile.toString(), remotePath));
        assertTrue(up.success(), "upload 应成功: " + up.errorMessage());

        // download 到另一本地文件
        Path downloaded = tempDir.resolve("downloaded.txt");
        RemoteResult down = runScp(GovernedScpTool.Input.download(
                config, remotePath, downloaded.toString()));
        assertTrue(down.success(), "download 应成功: " + down.errorMessage());

        // 内容一致
        String got = Files.readString(downloaded);
        assertEquals(payload, got, "round-trip 后内容应一致");

        // best-effort 清理远程文件
        try {
            runSsh(new GovernedSshTool.Input(config, "rm -f " + remotePath, null));
        } catch (Exception ignored) {
            // 清理失败不影响测试结论
        }
    }

    private RemoteResult runScp(GovernedScpTool.Input input) {
        String suffix = Long.toString(System.nanoTime());
        ActionEnvelope action = ActionEnvelope.forTool(
                "r4-scp-it", "r4-scp-it", "run-scp-it", "trace-scp-it-" + suffix,
                "agent-scp-it", null, null, "node-scp-it", 1, "scp_transfer",
                input.operation(), "scp://configured-host", input.toJson(),
                "action-scp-it-" + suffix, "key-scp-it-" + suffix,
                "executor-scp-it", null, null);
        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, new GovernedScpTool(transfer), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        assertTrue(result.output() instanceof GovernedScpTool.Output,
                "SCP must return the structured governed output");
        return ((GovernedScpTool.Output) result.output()).result();
    }

    private RemoteResult runSsh(GovernedSshTool.Input input) {
        String suffix = Long.toString(System.nanoTime());
        ActionEnvelope action = ActionEnvelope.forTool(
                "r4-scp-it", "r4-scp-it", "run-scp-it", "trace-ssh-it-" + suffix,
                "agent-scp-it", null, null, "node-ssh-it", 1, "ssh_command",
                "execute", "ssh://configured-host", input.toJson(),
                "action-ssh-it-" + suffix, "key-ssh-it-" + suffix,
                "executor-scp-it", null, null);
        GovernedToolExecutor.ExecutionResult result = new GovernedToolExecutor(ActionGate.instance())
                .execute(action, new GovernedSshTool(new SshExecutor()), input,
                        new ToolContext(action.agentId(), null, tempDir.toString()), allowingChecker());
        assertTrue(result.output() instanceof GovernedSshTool.Output,
                "SSH cleanup must return the structured governed output");
        return ((GovernedSshTool.Output) result.output()).result();
    }

    private static PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    com.ouisani.aios.core.tool.Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("scp integration fixture", "test");
            }
        };
    }

    private static int parseIntOr(String s, int def) {
        if (s == null || s.isBlank()) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
