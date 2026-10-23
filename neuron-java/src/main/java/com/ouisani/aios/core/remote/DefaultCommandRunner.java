package com.ouisani.aios.core.remote;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * {@link CommandRunner} 的生产实现 — 基于 {@link ProcessBuilder}。
 * <p>
 * 复用 {@code ExternalAgentRunner#executeExternalAgent} 的成熟模式：
 * <ul>
 *   <li>{@code redirectErrorStream(true)} — stdout/stderr 合并读取，避免管道阻塞</li>
 *   <li>逐行读 stdout 累积到 StringBuilder（有上限保护）</li>
 *   <li>{@code process.waitFor(timeout, SECONDS)} 超时后 {@code destroyForcibly}</li>
 *   <li>非零退出码不抛异常，由调用方判断 {@link CommandResult#exitCode()}</li>
 * </ul>
 * <p>
 * <b>兼容单例</b>：{@link #INSTANCE} 仅供尚未迁移的旧调用方使用。它的
 * {@link #run(List, Map, File, long)} 入口现在固定拒绝，不会产生 Process；新的
 * 调用方必须通过 {@link GovernedCommandTool} 进入 {@link #runGoverned}。
 *
 * @see CommandRunner
 */
public final class DefaultCommandRunner implements GovernedCommandRunner {

    private static final Logger log = LoggerFactory.getLogger(DefaultCommandRunner.class);

    /** 兼容实例；旧调用方通过 raw run 会得到固定拒绝。 */
    public static final DefaultCommandRunner INSTANCE =
            new DefaultCommandRunner(DefaultCommandRunner::startNativeProcess);

    /** stdout/stderr 合并后的最大长度，超出截断。 */
    private static final int MAX_OUTPUT_LENGTH = 1_000_000;

    private final ProcessStarter processStarter;

    DefaultCommandRunner(ProcessStarter processStarter) {
        this.processStarter = processStarter == null
                ? DefaultCommandRunner::startNativeProcess : processStarter;
    }

    @Override
    public CommandResult run(List<String> command, Map<String, String> env,
                              File workingDir, long timeoutSeconds) {
        if (command == null || command.isEmpty()) {
            return new CommandResult(-1, "", "empty command", false);
        }

        // The old interface remains source-compatible, but cannot cross the
        // native-process boundary.  This is deliberately before shell
        // resolution, environment handling, or ProcessBuilder creation.
        return new CommandResult(-1, "", "remote_command_requires_governed_executor", false);
    }

    /**
     * Execute one command after the canonical governed tool has authorized it.
     * The opaque token is consumed before any executable resolution or process
     * creation and cannot be reused for another native process.
     */
    public CommandResult runGoverned(List<String> command, Map<String, String> env,
                                     File workingDir, long timeoutSeconds,
                                     com.ouisani.aios.core.action.GovernedExecutionToken token) {
        if (command == null || command.isEmpty()) {
            return new CommandResult(-1, "", "empty command", false);
        }
        if (token == null || !token.consume()) {
            return new CommandResult(-1, "", "remote_command_requires_governed_executor", false);
        }
        return runInternal(command, env, workingDir, timeoutSeconds);
    }

    private CommandResult runInternal(List<String> command, Map<String, String> env,
                                      File workingDir, long timeoutSeconds) {

        List<String> resolvedCommand = new ArrayList<>(command);
        if (resolvedCommand.getFirst() != null
                && (resolvedCommand.getFirst().equalsIgnoreCase("bash")
                || resolvedCommand.getFirst().equalsIgnoreCase("sh"))) {
            resolvedCommand.set(0,
                    com.ouisani.aios.core.sandbox.ShellExecutableResolver.resolve(resolvedCommand.get(0)));
        }

        long start = System.currentTimeMillis();
        Process process;
        try {
            process = processStarter.start(List.copyOf(resolvedCommand), env, workingDir);
        } catch (Exception e) {
            log.warn("[DefaultCommandRunner] reason=spawn_failed executable={} argc={}",
                    safeExecutable(resolvedCommand), resolvedCommand.size());
            return new CommandResult(-1, "", "spawn_failed", false);
        }

        // 在独立线程中异步排空 stdout —— 否则 readLine() 会阻塞到进程退出，
        // 让 waitFor(timeout) 形同虚设（对不产生输出直到结束的进程尤为明显，如 sleep 5）。
        // destroyForcibly() 会关闭进程的 stdout 管道，让 reader 线程自然退出。
        StringBuilder output = new StringBuilder();
        Thread drainThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (output.length() < MAX_OUTPUT_LENGTH) {
                        output.append(line).append('\n');
                    }
                }
            } catch (Exception e) {
                log.warn("[DefaultCommandRunner] reason=output_read_failed executable={} argc={}",
                        safeExecutable(resolvedCommand), resolvedCommand.size());
            }
        }, "aios-cmd-drain");
        drainThread.setDaemon(true);
        drainThread.start();

        boolean finished;
        try {
            if (timeoutSeconds > 0) {
                finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            } else {
                process.waitFor();
                finished = true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            joinQuietly(drainThread);
            return new CommandResult(-1, output.toString(),
                    "interrupted", false);
        }

        if (!finished) {
            process.destroyForcibly();
            joinQuietly(drainThread);
            long elapsed = System.currentTimeMillis() - start;
            log.warn("[DefaultCommandRunner] reason=timeout elapsedMs={} executable={} argc={}",
                    elapsed, safeExecutable(resolvedCommand), resolvedCommand.size());
            return CommandResult.timeout();
        }

        // 进程正常退出 — 等 drain 线程读完残余输出（最多 2s，防止意外挂死）
        joinQuietly(drainThread);

        int exitCode = process.exitValue();
        String combined = output.toString();
        // 由于 redirectErrorStream(true)，combined 包含 stdout+stderr
        // 此处简化：全部作为 stdout 返回（stderr 留空），调用方按退出码判定
        return new CommandResult(exitCode, combined, "", false);
    }

    private static String safeExecutable(List<String> command) {
        if (command == null || command.isEmpty() || command.getFirst() == null
                || command.getFirst().isBlank()) return "<missing>";
        return command.getFirst();
    }

    /** The only ProcessBuilder leaf for this runner. */
    private static Process startNativeProcess(List<String> command, Map<String, String> env, File workingDir) throws IOException {
        ProcessBuilder processBuilder = new ProcessBuilder(command);
        com.ouisani.aios.core.sandbox.ShellExecutableResolver.configureEnvironment(
                processBuilder, command.getFirst());
        processBuilder.redirectErrorStream(true);
        if (workingDir != null) processBuilder.directory(workingDir);
        if (env != null && !env.isEmpty()) processBuilder.environment().putAll(env);
        return processBuilder.start();
    }

    @FunctionalInterface
    interface ProcessStarter {
        Process start(List<String> command, Map<String, String> env,
                      File workingDir) throws IOException;
    }

    /** 等 drain 线程结束，最多 2s（best-effort，避免测试挂死）。 */
    private static void joinQuietly(Thread t) {
        try {
            t.join(2_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
