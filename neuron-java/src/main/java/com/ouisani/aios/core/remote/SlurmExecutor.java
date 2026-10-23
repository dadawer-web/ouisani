package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.GovernedExecutionToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slurm 执行器 — 通过 {@code sbatch}+{@code sacct} CLI 在 Slurm 集群上提交并轮询批处理作业。
 * <p>
 * <b>执行流程</b>：
 * <ol>
 *   <li>生成 batch script（含 #SBATCH directives + 用户命令）</li>
 *   <li>{@code sbatch --parsable script.sh} → 解析 jobId</li>
 *   <li>每 {@link #pollIntervalMs} 轮询 {@code sacct -j <jobId> --format=State --noheader -P}</li>
 *   <li>终态（COMPLETED/FAILED/TIMEOUT/CANCELLED/...）→ 读取 {@code slurm-<jobId>.out}</li>
 *   <li>清理临时脚本与输出文件（best-effort）</li>
 * </ol>
 * <p>
 * <b>本地 vs 远程模式</b>：
 * <ul>
 *   <li>{@code slurmLoginHost} 为 null/空 → 本地 sbatch（集群头节点就是本机）</li>
 *   <li>{@code slurmLoginHost} 非空 → 所有 sbatch/sacct/cat 命令经内部 {@link SshExecutor}
 *       转发到登录节点。SSH 凭据复用 config 的 {@code user}/{@code privateKeyPath}/{@code knownHostsPath}</li>
 * </ul>
 * <p>
 * <b>同步阻塞</b>：{@link #execute} 阻塞到作业终态或总超时 {@link RemoteExecutorConfig#timeoutSeconds()}。
 *
 * @see RemoteExecutor
 * @see SshExecutor
 */
public final class SlurmExecutor implements RemoteExecutor {

    private static final Logger log = LoggerFactory.getLogger(SlurmExecutor.class);

    /** 默认轮询间隔（5 秒）。 */
    private static final long DEFAULT_POLL_INTERVAL_MS = 5000L;

    private final CommandRunner runner;
    private final SshExecutor sshExecutor;
    private long pollIntervalMs = DEFAULT_POLL_INTERVAL_MS;

    /**
     * jobId → workingDir 的瞬态映射 — submit 时记录作业的工作目录，retrieve 时取回
     * （{@link RemoteExecutor#retrieve} 接口签名无 workingDir 参数，但 readOutput/cleanup
     * 的 {@code cat slurm-<jobId>.out} 必须在 sbatch 运行目录执行才能找到输出文件）。
     * retrieve/超时路径移除条目，避免内存泄漏。
     */
    private final Map<String, String> jobWorkingDirs = new ConcurrentHashMap<>();

    /** 生产构造器。 */
    public SlurmExecutor() {
        this(DefaultCommandRunner.INSTANCE);
    }

    /** 测试构造器：注入 mock runner。 */
    public SlurmExecutor(CommandRunner runner) {
        this.runner = runner;
        this.sshExecutor = new SshExecutor(runner);
    }

    /** 设置轮询间隔（测试用，可设为 10ms 加速测试）。 */
    void setPollIntervalMs(long ms) {
        this.pollIntervalMs = ms;
    }

    @Override
    public RemoteResult execute(RemoteExecutorConfig config, String command, String workingDir) {
        if (config == null) return RemoteResult.configError("config is null");
        if (command == null || command.isBlank()) return RemoteResult.configError("command is empty");

        // Keep the legacy synchronous surface source-compatible, but do not
        // let it submit a batch job without a canonical ActionEnvelope.
        return RemoteResult.configError("slurm_requires_governed_executor");
    }

    // ════════════════════════════════════════════════════════════════
    //  异步 API（R4.1）— 真异步覆写
    // ════════════════════════════════════════════════════════════════

    @Override
    public RemoteJobHandle submit(RemoteExecutorConfig config, String command, String workingDir) {
        if (config == null) throw new RemoteJobException("config is null");
        if (command == null || command.isBlank()) throw new RemoteJobException("command is empty");

        // The legacy async surface remains source-compatible, but is
        // fail-closed. The fixed Tool below is the only submit entry that can
        // obtain the one-shot token after ActionGate and the Action Ledger.
        throw new RemoteJobException("slurm_requires_governed_executor");
    }

    /** Submit one Slurm batch job after the fixed governed Tool has authorized it. */
    public RemoteJobHandle submitGoverned(RemoteExecutorConfig config, String command,
                                           String workingDir, GovernedExecutionToken token) {
        if (config == null) throw new RemoteJobException("config is null");
        if (command == null || command.isBlank()) throw new RemoteJobException("command is empty");
        if (token == null || !(runner instanceof GovernedCommandRunner)) {
            throw new RemoteJobException("slurm_requires_governed_executor");
        }

        String script = buildBatchScript(config, command);
        SlurmCommandOutcome sbatchOutcome = runSbatchGoverned(config, script, workingDir, token);
        if (!sbatchOutcome.success) {
            throw new RemoteJobException("sbatch failed: " + sbatchOutcome.result.errorMessage());
        }
        String jobId = sbatchOutcome.jobId;
        // 记录工作目录，供 retrieve 的 readOutput/cleanup 使用（接口 retrieve 无 workingDir 参数）
        jobWorkingDirs.put(jobId, workingDir);
        return new RemoteJobHandle(jobId, "slurm", System.currentTimeMillis());
    }

    @Override
    public RemoteJobSnapshot poll(RemoteExecutorConfig config, RemoteJobHandle handle) {
        if (handle == null) throw new RemoteJobException("handle required");
        // Keep the legacy polling surface source-compatible, but never let a
        // caller reach sacct without an authorized action context.
        return new RemoteJobSnapshot(handle, RemoteJobStatus.UNKNOWN, "",
                "slurm_requires_governed_executor", 0L);
    }

    /** Poll one Slurm job after the fixed governed Tool has authorized it. */
    public RemoteJobSnapshot pollGoverned(RemoteExecutorConfig config,
                                           RemoteJobHandle handle,
                                           GovernedExecutionToken token) {
        if (config == null) throw new RemoteJobException("config is null");
        if (handle == null) throw new RemoteJobException("handle required");
        if (!isSafeJobId(handle.jobId())) throw new RemoteJobException("jobId invalid");
        if (token == null || !(runner instanceof GovernedCommandRunner)) {
            throw new RemoteJobException("slurm_requires_governed_executor");
        }

        // sacct 按 jobId 全局查询，workingDir 不影响（传 null 即可）
        SlurmCommandOutcome stateOutcome = runSacctGoverned(config, handle.jobId(), null, token);
        if (!stateOutcome.success) {
            String reason = stateOutcome.result == null ? "slurm_poll_failed"
                    : stateOutcome.result.errorMessage();
            return new RemoteJobSnapshot(handle, RemoteJobStatus.UNKNOWN, "", reason, 0L);
        }
        String state = stateOutcome.jobId; // 复用字段名存 state
        RemoteJobStatus status = mapSlurmState(state);
        return new RemoteJobSnapshot(handle, status, "", "", 0L);
    }

    /**
     * Legacy cancellation compatibility surface.  A caller must use the fixed
     * governed Tool so a cancellation is bound to identity, policy, approval
     * and the durable Action Ledger before scancel is started.
     */
    public RemoteResult cancel(RemoteExecutorConfig config, RemoteJobHandle handle) {
        if (config == null) return RemoteResult.configError("config is null");
        if (handle == null) return RemoteResult.configError("handle required");
        return RemoteResult.configError("slurm_requires_governed_executor");
    }

    /** Cancel one Slurm job after the fixed governed Tool has authorized it. */
    public RemoteResult cancelGoverned(RemoteExecutorConfig config,
                                       RemoteJobHandle handle,
                                       String workingDir,
                                       GovernedExecutionToken token) {
        if (config == null) return RemoteResult.configError("config is null");
        if (handle == null) return RemoteResult.configError("handle required");
        if (!"slurm".equalsIgnoreCase(handle.executorType())
                || !isSafeJobId(handle.jobId())) {
            return RemoteResult.configError("slurm_job_handle_invalid");
        }
        if (token == null || !(runner instanceof GovernedCommandRunner)) {
            return RemoteResult.configError("slurm_requires_governed_executor");
        }
        String effectiveWorkingDir = workingDir == null
                ? jobWorkingDirs.getOrDefault(handle.jobId(), null) : workingDir;
        return scancelGoverned(config, handle.jobId(), effectiveWorkingDir, token);
    }

    /** Read one Slurm output pair after the fixed governed Tool has authorized it. */
    public RemoteResult readOutputGoverned(RemoteExecutorConfig config,
                                           RemoteJobHandle handle,
                                           String workingDir,
                                           GovernedExecutionToken token) {
        if (config == null) return RemoteResult.configError("config is null");
        if (handle == null) return RemoteResult.configError("handle required");
        if (!"slurm".equalsIgnoreCase(handle.executorType())
                || !isSafeJobId(handle.jobId())) {
            return RemoteResult.configError("slurm_job_handle_invalid");
        }
        if (token == null || !(runner instanceof GovernedCommandRunner)) {
            return RemoteResult.configError("slurm_requires_governed_executor");
        }
        String effectiveWorkingDir = workingDir == null
                ? jobWorkingDirs.getOrDefault(handle.jobId(), null) : workingDir;
        return readOutputGovernedInternal(config, handle.jobId(), effectiveWorkingDir, token);
    }

    /**
     * Legacy cleanup compatibility surface.  Removing Slurm output is still a
     * real remote/process side effect and must be represented by a governed
     * action before it can run.
     */
    public RemoteResult cleanup(RemoteExecutorConfig config, RemoteJobHandle handle) {
        if (config == null) return RemoteResult.configError("config is null");
        if (handle == null) return RemoteResult.configError("handle required");
        return RemoteResult.configError("slurm_requires_governed_executor");
    }

    /** Remove one Slurm job's output files after governed authorization. */
    public RemoteResult cleanupGoverned(RemoteExecutorConfig config,
                                        RemoteJobHandle handle,
                                        String workingDir,
                                        GovernedExecutionToken token) {
        if (config == null) return RemoteResult.configError("config is null");
        if (handle == null) return RemoteResult.configError("handle required");
        if (!"slurm".equalsIgnoreCase(handle.executorType())
                || !isSafeJobId(handle.jobId())) {
            return RemoteResult.configError("slurm_job_handle_invalid");
        }
        if (token == null || !(runner instanceof GovernedCommandRunner)) {
            return RemoteResult.configError("slurm_requires_governed_executor");
        }
        String effectiveWorkingDir = workingDir == null
                ? jobWorkingDirs.getOrDefault(handle.jobId(), null) : workingDir;
        RemoteResult result = cleanupGovernedInternal(
                config, handle.jobId(), effectiveWorkingDir, token);
        if (result.success()) jobWorkingDirs.remove(handle.jobId());
        return result;
    }

    @Override
    public RemoteResult retrieve(RemoteExecutorConfig config, RemoteJobHandle handle) {
        if (config == null) return RemoteResult.configError("config is null");
        if (handle == null) return RemoteResult.configError("handle required");
        // Retrieval combines status, output access and cleanup.  Keeping this
        // legacy surface fail-closed is necessary because it would otherwise
        // invoke two ungoverned leaves after the raw poll has been denied.
        return RemoteResult.configError("slurm_requires_governed_executor");
    }

    /**
     * 把 Slurm State 字符串映射为 {@link RemoteJobStatus}。
     * <p>
     * COMPLETED* → COMPLETED；TIMEOUT* → TIMEOUT；CANCELLED* → CANCELLED；
     * 其他终态（FAILED/OUT_OF_MEMORY/NODE_FAIL/BOOT_FAIL）→ FAILED；非终态 → RUNNING。
     */
    static RemoteJobStatus mapSlurmState(String state) {
        if (state == null || state.isBlank()) return RemoteJobStatus.RUNNING;
        String upper = state.toUpperCase();
        if (upper.startsWith("COMPLETED")) return RemoteJobStatus.COMPLETED;
        if (upper.startsWith("TIMEOUT")) return RemoteJobStatus.TIMEOUT;
        if (upper.startsWith("CANCELLED")) return RemoteJobStatus.CANCELLED;
        if (isTerminalState(state)) return RemoteJobStatus.FAILED; // 其余终态归 FAILED
        return RemoteJobStatus.RUNNING;
    }

    @Override
    public String type() {
        return "slurm";
    }

    // ════════════════════════════════════════════════════════════════
    //  batch script 生成（package-private 便于测试断言）
    // ════════════════════════════════════════════════════════════════

    /** 生成 Slurm batch script 内容。 */
    static String buildBatchScript(RemoteExecutorConfig config, String command) {
        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/bash\n");
        if (config.partition() != null && !config.partition().isBlank()) {
            sb.append("#SBATCH --partition=").append(config.partition()).append("\n");
        }
        if (config.timeLimitMinutes() > 0) {
            sb.append("#SBATCH --time=").append(config.timeLimitMinutes()).append("\n");
        }
        if (config.cpus() > 0) {
            sb.append("#SBATCH --cpus-per-task=").append(config.cpus()).append("\n");
        }
        if (config.gpus() > 0) {
            sb.append("#SBATCH --gres=gpu:").append(config.gpus()).append("\n");
        }
        sb.append("#SBATCH --output=slurm-%j.out\n");
        sb.append("#SBATCH --error=slurm-%j.err\n");
        sb.append("\n");
        // env 注入到 batch script（作业运行时生效）
        if (config.env() != null && !config.env().isEmpty()) {
            for (Map.Entry<String, String> e : config.env().entrySet()) {
                sb.append("export ").append(e.getKey()).append("=")
                        .append(SshExecutor.shellQuote(e.getValue() == null ? "" : e.getValue()))
                        .append("\n");
            }
        }
        sb.append(command).append("\n");
        return sb.toString();
    }

    // ════════════════════════════════════════════════════════════════
    //  sbatch / sacct / cat / scancel / cleanup
    // ════════════════════════════════════════════════════════════════

    /** 内部多用途结果：sbatch 成功时 jobId 存作业 ID，sacct 成功时 jobId 存 state。 */
    private record SlurmCommandOutcome(boolean success, String jobId, RemoteResult result) {
        static SlurmCommandOutcome ok(String jobId) {
            return new SlurmCommandOutcome(true, jobId, null);
        }
        static SlurmCommandOutcome fail(RemoteResult r) {
            return new SlurmCommandOutcome(false, null, r);
        }
        static SlurmCommandOutcome okWithResult(RemoteResult r) {
            return new SlurmCommandOutcome(true, null, r);
        }
    }

    /**
     * Legacy submission leaf. It intentionally contains no side effect and
     * stays as a named fail-closed compatibility point for old callers.
     */
    private SlurmCommandOutcome runSbatch(RemoteExecutorConfig config, String script, String workingDir) {
        return SlurmCommandOutcome.fail(RemoteResult.configError("slurm_requires_governed_executor"));
    }

    /** Submit one batch script after ActionGate/Action Ledger authorization. */
    private SlurmCommandOutcome runSbatchGoverned(RemoteExecutorConfig config, String script, String workingDir, GovernedExecutionToken token) {
        if (token == null || !(runner instanceof GovernedCommandRunner governedRunner)) {
            return SlurmCommandOutcome.fail(
                    RemoteResult.configError("slurm_requires_governed_executor"));
        }
        if (config.slurmViaLoginNode()) {
            // 远程：通过 ssh + heredoc 把 script 喂给 sbatch --parsable
            String remoteCmd = "sbatch --parsable << 'AIOS_SBATCH_EOF'\n"
                    + script
                    + "AIOS_SBATCH_EOF";
            RemoteExecutorConfig sshCfg = deriveSshConfig(config);
            RemoteResult r = sshExecutor.executeGoverned(sshCfg, remoteCmd, workingDir, token);
            if (!r.success()) {
                return SlurmCommandOutcome.fail(RemoteResult.failure(r.exitCode(), r.stdout(), r.stderr(), r.durationMs()));
            }
            String jobId = parseJobId(r.stdout());
            if (jobId == null) {
                return SlurmCommandOutcome.fail(RemoteResult.configError(
                        "cannot parse jobId from sbatch output: " + r.stdout()));
            }
            return SlurmCommandOutcome.ok(jobId);
        }

        // 本地：写 temp script 文件，sbatch --parsable <file>
        Path tempScript = null;
        try {
            tempScript = Files.createTempFile("aios-slurm-", ".sh");
            Files.writeString(tempScript, script);
            tempScript.toFile().setExecutable(true);
            File wd = workingDir != null ? new File(workingDir) : null;
            CommandRunner.CommandResult r = governedRunner.runGoverned(
                    List.of("sbatch", "--parsable", tempScript.toString()),
                    null, wd, config.timeoutSeconds(), token);
            if (r.timedOut()) {
                return SlurmCommandOutcome.fail(RemoteResult.timeout(r.exitCode() >= 0 ? r.exitCode() : 0));
            }
            if (r.exitCode() != 0) {
                return SlurmCommandOutcome.fail(RemoteResult.failure(
                        r.exitCode(), r.stdout(), r.stderr(), 0));
            }
            String jobId = parseJobId(r.stdout());
            if (jobId == null) {
                return SlurmCommandOutcome.fail(RemoteResult.configError(
                        "cannot parse jobId from sbatch output: " + r.stdout()));
            }
            return SlurmCommandOutcome.ok(jobId);
        } catch (Exception e) {
            return SlurmCommandOutcome.fail(RemoteResult.configError(
                    "sbatch failed: " + e.getMessage()));
        } finally {
            if (tempScript != null) {
                try { Files.deleteIfExists(tempScript); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Legacy sacct leaf. It intentionally contains no side effect and stays
     * as a named fail-closed compatibility point for old callers.
     */
    private SlurmCommandOutcome runSacct(RemoteExecutorConfig config, String jobId, String workingDir) {
        return SlurmCommandOutcome.fail(RemoteResult.configError("slurm_requires_governed_executor"));
    }

    /** 查询作业状态：sacct -j <jobId> --format=State --noheader -P。 */
    private SlurmCommandOutcome runSacctGoverned(RemoteExecutorConfig config, String jobId, String workingDir, GovernedExecutionToken token) {
        if (token == null || !(runner instanceof GovernedCommandRunner governedRunner)
                || !isSafeJobId(jobId)) {
            return SlurmCommandOutcome.fail(
                    RemoteResult.configError("slurm_requires_governed_executor"));
        }
        String sacctCmd = "sacct -j " + jobId + " --format=State --noheader -P | head -1";
        if (config.slurmViaLoginNode()) {
            RemoteExecutorConfig sshCfg = deriveSshConfig(config);
            RemoteResult r = sshExecutor.executeGoverned(sshCfg, sacctCmd, workingDir, token);
            if (!r.success()) {
                return SlurmCommandOutcome.fail(r);
            }
            return SlurmCommandOutcome.ok(r.stdout().trim());
        }
        File wd = workingDir != null ? new File(workingDir) : null;
        CommandRunner.CommandResult r = governedRunner.runGoverned(
                List.of("sh", "-c", sacctCmd),
                null, wd, Math.min(config.timeoutSeconds(), 60), token);
        if (r.timedOut() || r.exitCode() != 0) {
            return SlurmCommandOutcome.fail(RemoteResult.failure(
                r.exitCode(), r.stdout(), r.stderr(), 0));
        }
        return SlurmCommandOutcome.ok(r.stdout().trim());
    }

    /** Slurm job identifiers are numeric; reject shell metacharacters before heredoc/argv construction. */
    private static boolean isSafeJobId(String jobId) {
        return jobId != null && jobId.matches("\\d+");
    }

    /**
     * Legacy output leaf.  It intentionally contains no side effect and stays
     * as a named fail-closed compatibility point for old callers.
     */
    private SlurmCommandOutcome readOutput(RemoteExecutorConfig config, String jobId, String workingDir) {
        return SlurmCommandOutcome.fail(RemoteResult.configError("slurm_requires_governed_executor"));
    }

    /** Read stdout and stderr with one governed process/token boundary. */
    private RemoteResult readOutputGovernedInternal(RemoteExecutorConfig config, String jobId,
                                                     String workingDir, GovernedExecutionToken token) {
        String outputCmd = "cat slurm-" + jobId + ".out 2>/dev/null; printf '\\n"
                + OUTPUT_SEPARATOR + "\\n'; cat slurm-" + jobId + ".err 2>/dev/null";
        if (config.slurmViaLoginNode()) {
            RemoteExecutorConfig sshCfg = deriveSshConfig(config);
            RemoteResult remote = sshExecutor.executeGoverned(sshCfg, outputCmd, workingDir, token);
            return remote.success() ? splitOutput(remote.stdout(), remote.durationMs()) : remote;
        }

        if (!(runner instanceof GovernedCommandRunner governedRunner)) {
            return RemoteResult.configError("slurm_requires_governed_executor");
        }
        File wd = workingDir != null ? new File(workingDir) : null;
        CommandRunner.CommandResult local = governedRunner.runGoverned(
                List.of("sh", "-c", outputCmd), null, wd,
                Math.min(config.timeoutSeconds(), 30), token);
        if (local.timedOut()) return RemoteResult.timeout(0L);
        if (local.exitCode() != 0) {
            return RemoteResult.failure(local.exitCode(), "", "", 0L);
        }
        return splitOutput(local.stdout(), 0L);
    }

    private static final String OUTPUT_SEPARATOR = "AIOS_SLURM_OUTPUT_SEPARATOR";

    private static RemoteResult splitOutput(String combined, long durationMs) {
        String value = combined == null ? "" : combined;
        int separator = value.indexOf(OUTPUT_SEPARATOR);
        if (separator < 0) {
            return RemoteResult.success(value, durationMs);
        }
        String stdout = value.substring(0, separator);
        String stderr = value.substring(separator + OUTPUT_SEPARATOR.length());
        if (stdout.endsWith("\n")) stdout = stdout.substring(0, stdout.length() - 1);
        if (stderr.startsWith("\n")) stderr = stderr.substring(1);
        return new RemoteResult(0, stdout, stderr, durationMs, true, "");
    }

    /**
     * Legacy cancellation leaf.  It intentionally contains no side effect and
     * stays as a named fail-closed compatibility point for old callers.
     */
    private RemoteResult scancel(RemoteExecutorConfig config, String jobId, String workingDir) {
        return RemoteResult.configError("slurm_requires_governed_executor");
    }

    /** Cancel one job after ActionGate/Action Ledger authorization. */
    private RemoteResult scancelGoverned(RemoteExecutorConfig config, String jobId,
                                          String workingDir, GovernedExecutionToken token) {
        if (token == null || !(runner instanceof GovernedCommandRunner governedRunner)
                || !isSafeJobId(jobId)) {
            return RemoteResult.configError("slurm_requires_governed_executor");
        }
        try {
            if (config.slurmViaLoginNode()) {
                RemoteExecutorConfig sshCfg = deriveSshConfig(config);
                RemoteResult result = sshExecutor.executeGoverned(
                        sshCfg, "scancel " + jobId, workingDir, token);
                if (result.success()) return RemoteResult.success("", result.durationMs());
                return RemoteResult.failure(result.exitCode(), "", "", result.durationMs());
            }

            File wd = workingDir != null ? new File(workingDir) : null;
            CommandRunner.CommandResult result = governedRunner.runGoverned(
                    List.of("scancel", jobId), null, wd,
                    Math.min(config.timeoutSeconds(), 30), token);
            if (result.timedOut()) return RemoteResult.timeout(0L);
            if (result.exitCode() == 0) return RemoteResult.success("", 0L);
            return RemoteResult.failure(result.exitCode(), "", "", 0L);
        } catch (Exception failure) {
            log.warn("[SlurmExecutor] reason=slurm_cancel_failed class={}",
                    failure.getClass().getSimpleName());
            return RemoteResult.configError("slurm_cancel_failed");
        }
    }

    /**
     * Legacy cleanup leaf.  It intentionally contains no side effect and
     * stays as a named fail-closed compatibility point for old callers.
     */
    private RemoteResult cleanup(RemoteExecutorConfig config, String jobId, String workingDir) {
        return RemoteResult.configError("slurm_requires_governed_executor");
    }

    /** Remove output files with one governed process/token boundary. */
    private RemoteResult cleanupGovernedInternal(RemoteExecutorConfig config, String jobId,
                                                 String workingDir, GovernedExecutionToken token) {
        if (token == null || !(runner instanceof GovernedCommandRunner governedRunner)
                || !isSafeJobId(jobId)) {
            return RemoteResult.configError("slurm_requires_governed_executor");
        }
        String rmCmd = "rm -f slurm-" + jobId + ".out slurm-" + jobId + ".err";
        try {
            if (config.slurmViaLoginNode()) {
                RemoteExecutorConfig sshCfg = deriveSshConfig(config);
                RemoteResult result = sshExecutor.executeGoverned(
                        sshCfg, rmCmd, workingDir, token);
                if (result.success()) return RemoteResult.success("", result.durationMs());
                return RemoteResult.failure(result.exitCode(), "", "", result.durationMs());
            }

            File wd = workingDir != null ? new File(workingDir) : null;
            CommandRunner.CommandResult result = governedRunner.runGoverned(
                    List.of("sh", "-c", rmCmd), null, wd,
                    Math.min(config.timeoutSeconds(), 30), token);
            if (result.timedOut()) return RemoteResult.timeout(0L);
            if (result.exitCode() == 0) return RemoteResult.success("", 0L);
            return RemoteResult.failure(result.exitCode(), "", "", 0L);
        } catch (Exception failure) {
            log.warn("[SlurmExecutor] reason=slurm_cleanup_failed class={}",
                    failure.getClass().getSimpleName());
            return RemoteResult.configError("slurm_cleanup_failed");
        }
    }

    /** 从 Slurm config 派生 SSH config（用于远程模式连登录节点）。 */
    private static RemoteExecutorConfig deriveSshConfig(RemoteExecutorConfig config) {
        return new RemoteExecutorConfig(
                "ssh",
                config.slurmLoginHost(),
                config.port(),
                config.user(),
                config.privateKeyPath(),
                config.knownHostsPath(),
                null, null, 0, 0, 0, config.remoteWorkDir(),
                null, null, null, null, null,
                config.timeoutSeconds(),
                config.env());
    }

    // ════════════════════════════════════════════════════════════════
    //  jobId / state 解析（package-private 便于测试）
    // ════════════════════════════════════════════════════════════════

    /** 解析 sbatch 输出为 jobId。支持 {@code --parsable}（纯数字）和默认格式（"Submitted batch job 12345"）。 */
    static String parseJobId(String sbatchOutput) {
        if (sbatchOutput == null || sbatchOutput.isBlank()) return null;
        String trimmed = sbatchOutput.trim();
        // --parsable: 纯数字
        if (trimmed.matches("\\d+")) return trimmed;
        // 默认格式: "Submitted batch job 12345"
        String[] parts = trimmed.split("\\s+");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (parts[i].matches("\\d+")) return parts[i];
        }
        return null;
    }

    /** 是否为 Slurm 终态（不再变化的状态）。 */
    static boolean isTerminalState(String state) {
        if (state == null || state.isBlank()) return false;
        String upper = state.toUpperCase();
        return upper.startsWith("COMPLETED")
                || upper.startsWith("FAILED")
                || upper.startsWith("TIMEOUT")
                || upper.startsWith("CANCELLED")
                || upper.startsWith("OUT_OF_MEMORY")
                || upper.startsWith("NODE_FAIL")
                || upper.startsWith("BOOT_FAIL");
    }

    /** 是否为成功终态。 */
    static boolean isCompletedState(String state) {
        return state != null && state.toUpperCase().startsWith("COMPLETED");
    }
}
