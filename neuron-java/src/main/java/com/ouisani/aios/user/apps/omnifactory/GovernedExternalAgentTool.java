package com.ouisani.aios.user.apps.omnifactory;

import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Fixed Tool for the experimental external-agent Process boundary.
 *
 * <p>Prompt staging and Process creation are deliberately in the same Tool
 * invocation.  {@link GovernedExecutionToken} is consumed before either
 * operation, while the enclosing {@code GovernedToolExecutor} performs the
 * ActionGate, approval, digest and durable Action Ledger steps.  The raw
 * {@link ExternalAgentRunner} compatibility path never calls this Tool
 * without an explicitly injected canonical boundary.</p>
 */
public final class GovernedExternalAgentTool implements Tool<GovernedExternalAgentTool.Input> {

    private static final int MAX_OUTPUT_LENGTH = 50_000;

    private final ProcessStarter processStarter;
    private final PromptFileWriter promptFileWriter;

    /** Production composition: native ProcessBuilder is only below this Tool. */
    public GovernedExternalAgentTool() {
        this(GovernedExternalAgentTool::startNativeProcess,
                GovernedExternalAgentTool::writePromptFile);
    }

    /** Offline seam for tests and controlled local compositions. */
    public GovernedExternalAgentTool(ProcessStarter processStarter,
                                     PromptFileWriter promptFileWriter) {
        this.processStarter = Objects.requireNonNull(processStarter,
                "external agent process starter must not be null");
        this.promptFileWriter = Objects.requireNonNull(promptFileWriter,
                "external agent prompt writer must not be null");
    }

    @Override
    public String name() {
        return "external_agent";
    }

    @Override
    public String description() {
        return "Run an explicitly governed external agent process";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"agentType\",\"workingDir\",\"prompt\"],"
                + "\"properties\":{\"agentType\":{\"type\":\"string\"},"
                + "\"workingDir\":{\"type\":\"string\"},"
                + "\"timeoutSeconds\":{\"type\":\"integer\"},"
                + "\"promptDigest\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("external_agent_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null || !token.consume()) {
            return ToolOutput.fail("external_agent_requires_governed_executor");
        }
        if (!input.usePromptFile()) return ToolOutput.fail("external_agent_prompt_file_required");

        Path workingDirectory;
        try {
            workingDirectory = Path.of(input.workingDir()).toAbsolutePath().normalize();
        } catch (RuntimeException invalidPath) {
            return ToolOutput.fail("external_agent_working_dir_invalid");
        }

        Path promptFile;
        try {
            promptFile = promptFileWriter.write(input.prompt(), workingDirectory,
                    input.promptFileName());
        } catch (IOException | RuntimeException writeFailure) {
            return ToolOutput.fail("external_agent_prompt_write_failed");
        }
        if (promptFile == null) return ToolOutput.fail("external_agent_prompt_write_failed");

        List<String> command;
        try {
            command = buildCommand(input, promptFile);
        } catch (RuntimeException invalidCommand) {
            return ToolOutput.fail("external_agent_command_invalid");
        }

        Process process;
        try {
            process = processStarter.start(command, input.environment(), workingDirectory.toFile());
        } catch (Exception startFailure) {
            // A starter is a side-effect boundary.  Treat an ambiguous
            // failure as IN_DOUBT in the durable executor, never as retryable.
            throw new IllegalStateException("external_agent_start_in_doubt");
        }
        if (process == null) throw new IllegalStateException("external_agent_start_in_doubt");

        String output;
        try {
            output = readOutput(process);
            boolean finished = process.waitFor(input.timeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new Output("", -1, true);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("external_agent_interrupted");
        } catch (IOException outputFailure) {
            throw new IllegalStateException("external_agent_output_in_doubt");
        }

        return new Output(output, process.exitValue(), false);
    }

    @Override
    public boolean replayableOutput() {
        return false;
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    private static String readOutput(Process process) throws IOException {
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (output.length() < MAX_OUTPUT_LENGTH) {
                    int remaining = MAX_OUTPUT_LENGTH - output.length();
                    output.append(line, 0, Math.min(line.length(), remaining));
                    if (output.length() < MAX_OUTPUT_LENGTH) output.append('\n');
                }
            }
        }
        if (output.length() > MAX_OUTPUT_LENGTH) {
            return output.substring(0, MAX_OUTPUT_LENGTH);
        }
        return output.toString();
    }

    private static List<String> buildCommand(Input input, Path promptFile) {
        String agentType = input.agentType().toLowerCase(Locale.ROOT);
        String promptPath = promptFile.toString();
        return switch (agentType) {
            case "claude-code", "claude" -> List.of(
                    "claude", "--print", "--input-file", promptPath);
            case "codex" -> List.of(
                    "codex", "--quiet", "--input-file", promptPath);
            case "swe-agent" -> List.of(
                    "python3", "-m", "sweagent", "--config", "default", "--task", promptPath);
            case "aider" -> List.of(
                    "aider", "--message-file", promptPath, "--no-auto-commits");
            default -> {
                String shell = input.command().isBlank()
                        ? "cat -- " + quoteForShell(promptPath)
                        : input.command().replace("{prompt}", quoteForShell(promptPath));
                yield List.of("bash", "-c", shell);
            }
        };
    }

    private static String quoteForShell(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    /** The only production ProcessBuilder leaf for this external-agent Tool. */
    private static Process startNativeProcess(List<String> command, Map<String, String> environment, File workingDirectory) throws IOException {
        ProcessBuilder process = new ProcessBuilder(command);
        if (workingDirectory != null) process.directory(workingDirectory);
        process.redirectErrorStream(true);
        Map<String, String> env = process.environment();
        if (environment != null) env.putAll(environment);
        env.put("DEBIAN_FRONTEND", "noninteractive");
        env.put("TERM", "dumb");
        return process.start();
    }

    /** The only production prompt file mutation for this Tool. */
    private static Path writePromptFile(String prompt, Path workingDirectory, String promptFileName) throws IOException {
        if (prompt == null || workingDirectory == null || !safePromptFileName(promptFileName)) {
            throw new IOException("external agent prompt path invalid");
        }
        Path directory = workingDirectory.toAbsolutePath().normalize();
        Path promptFile = directory.resolve(promptFileName).normalize();
        if (!promptFile.startsWith(directory)) throw new IOException("external agent prompt path invalid");
        Files.createDirectories(directory);
        Files.writeString(promptFile, prompt, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        return promptFile;
    }

    private static boolean safePromptFileName(String value) {
        return value != null && !value.isBlank() && !value.equals(".") && !value.equals("..")
                && !value.contains("/") && !value.contains("\\")
                && value.equals(value.trim());
    }

    /** Immutable input; sensitive bodies are fingerprinted, never serialized. */
    public record Input(
            String agentType,
            String command,
            String workingDir,
            int timeoutSeconds,
            Map<String, String> environment,
            String outputFormat,
            boolean usePromptFile,
            String promptFileName,
            String prompt
    ) implements ToolInput {
        public Input {
            agentType = clean(agentType, "custom");
            command = clean(command, "");
            workingDir = requireText(workingDir, "workingDir");
            if (timeoutSeconds < 1 || timeoutSeconds > 86_400) {
                throw new IllegalArgumentException("external agent timeout is out of range");
            }
            Map<String, String> copy = new LinkedHashMap<>();
            if (environment != null) {
                environment.forEach((key, value) -> copy.put(
                        requireText(key, "environment key"), value == null ? "" : value));
            }
            environment = Map.copyOf(copy);
            outputFormat = clean(outputFormat, "raw");
            promptFileName = clean(promptFileName, ".aios_prompt.txt");
            prompt = Objects.requireNonNull(prompt, "external agent prompt must not be null");
        }

        public static Input from(ExternalAgentExecutionBoundary.Request request) {
            Objects.requireNonNull(request, "external agent request must not be null");
            return new Input(request.agentType(), request.command(), request.workingDir(),
                    request.timeoutSeconds(), request.environment(), request.outputFormat(),
                    request.usePromptFile(), request.promptFileName(), request.prompt());
        }

        @Override
        public String toJson() {
            return "{\"agentType\":" + quote(agentType)
                    + ",\"commandDigest\":" + quote(fingerprint(command))
                    + ",\"workingDirDigest\":" + quote(fingerprint(workingDir))
                    + ",\"timeoutSeconds\":" + timeoutSeconds
                    + ",\"environmentDigest\":" + quote(fingerprintMap(environment))
                    + ",\"outputFormat\":" + quote(outputFormat)
                    + ",\"usePromptFile\":" + usePromptFile
                    + ",\"promptFileNameDigest\":" + quote(fingerprint(promptFileName))
                    + ",\"promptDigest\":" + quote(fingerprint(prompt))
                    + ",\"promptLength\":" + prompt.length() + "}";
        }

        private static String clean(String value, String fallback) {
            return value == null || value.isBlank() ? fallback : value.trim();
        }

        private static String requireText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }

        private static String quote(String value) {
            return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }

        private static String fingerprintMap(Map<String, String> values) {
            List<String> entries = new ArrayList<>();
            values.forEach((key, value) -> entries.add(key + "=" + value));
            entries.sort(String::compareTo);
            return fingerprint(String.join("\u0000", entries));
        }

        private static String fingerprint(String value) {
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256")
                        .digest(value.getBytes(StandardCharsets.UTF_8));
                return "sha256:" + HexFormat.of().formatHex(hash);
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("SHA-256 is unavailable", unavailable);
            }
        }
    }

    /** Native-process injection seam; production uses the exact leaf above. */
    @FunctionalInterface
    public interface ProcessStarter {
        Process start(List<String> command, Map<String, String> environment,
                      File workingDirectory) throws IOException;
    }

    /** Prompt staging injection seam; production uses the exact file leaf above. */
    @FunctionalInterface
    public interface PromptFileWriter {
        Path write(String prompt, Path workingDirectory, String promptFileName) throws IOException;
    }

    /** Immediate output; external output is sensitive and never replayed from the ledger. */
    public record Output(String text, int exitCode, boolean timedOut) implements ToolOutput {
        public Output {
            text = text == null ? "" : text;
        }

        @Override
        public boolean success() {
            return exitCode == 0 && !timedOut;
        }

        @Override
        public String toText() {
            if (success()) return text;
            if (timedOut) return "ERROR: external_agent_timed_out";
            return "ERROR: external_agent_failed";
        }

        @Override
        public boolean sensitive() {
            return true;
        }
    }
}
