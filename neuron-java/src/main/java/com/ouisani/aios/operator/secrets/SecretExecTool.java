package com.ouisani.aios.operator.secrets;

import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Governed adapter for the legacy {@code SecretRef(exec:...)} source.
 *
 * <p>The old resolver is deliberately not allowed to execute a command.  A
 * caller that really needs an exec-backed secret must put this fixed tool in a
 * {@code GovernedToolExecutor} with a canonical ActionEnvelope.  The command
 * itself is never logged and the returned value is marked sensitive so the
 * durable ledger stores only a redacted summary.</p>
 */
public final class SecretExecTool implements Tool<SecretExecTool.Input> {

    public static final String NAME = "secret_exec";
    private static final long TIMEOUT_MILLIS = 5_000L;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(SecretExecTool.class);

    private final ProcessStarter processStarter;

    /** Production composition uses the bounded native process leaf below. */
    public SecretExecTool() {
        this(SecretExecTool::startNativeProcess);
    }

    /** Package-private seam for deterministic tests; never accepts a command fallback. */
    SecretExecTool(ProcessStarter processStarter) {
        this.processStarter = Objects.requireNonNull(processStarter, "processStarter");
    }

    @FunctionalInterface
    interface ProcessStarter {
        Process start(String command) throws Exception;
    }

    /** Input is intentionally fixed to an exec SecretRef and is digest-bound by the facade. */
    public record Input(SecretRef ref) implements ToolInput {
        public Input {
            Objects.requireNonNull(ref, "ref");
            if (!"exec".equals(ref.source())) {
                throw new IllegalArgumentException("secret_exec requires an exec SecretRef");
            }
        }

        @Override
        public String toJson() {
            return "{\"source\":\"exec\",\"provider\":\""
                    + escape(ref.provider()) + "\",\"id\":\""
                    + escape(ref.id()) + "\"}";
        }
    }

    /** Immediate result for the authorized caller; never persisted as plaintext. */
    public record SecretOutput(String secret) implements ToolOutput {
        public SecretOutput {
            if (secret == null || secret.isBlank()) {
                throw new IllegalArgumentException("secret output must not be blank");
            }
        }

        @Override
        public boolean success() {
            return true;
        }

        @Override
        public String toText() {
            return secret;
        }

        @Override
        public boolean sensitive() {
            return true;
        }
    }

    /** A completed secret cannot be reconstructed from a redacted ledger summary. */
    @Override
    public boolean replayableOutput() {
        return false;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Resolve an exec-backed SecretRef; canonical governance is required";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"source\",\"provider\",\"id\"]}";
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (context == null || context.governedExecutionToken() == null) {
            log.warn("[SecretExecTool] reason=governance_context_required");
            return ToolOutput.fail("secret_exec_requires_governed_executor");
        }
        if (input == null || input.ref() == null) {
            return ToolOutput.fail("secret_exec_input_required");
        }
        GovernedExecutionToken token = context.governedExecutionToken();
        if (!token.consume()) {
            log.warn("[SecretExecTool] reason=governance_token_reused");
            return ToolOutput.fail("governance_token_reused");
        }

        Process process = null;
        try {
            // The command is intentionally never included in logs or errors.
            process = processStarter.start(input.ref().id());
            if (process == null) return ToolOutput.fail("secret_exec_process_start_failed");
            if (!process.waitFor(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return ToolOutput.fail("secret_exec_timeout");
            }
            String output = readBounded(process);
            if (process.exitValue() != 0) return ToolOutput.fail("secret_exec_failed");
            if (output.isBlank()) return ToolOutput.fail("secret_exec_empty_output");
            return new SecretOutput(output.trim());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            return ToolOutput.fail("secret_exec_interrupted");
        } catch (Exception failure) {
            if (process != null) process.destroyForcibly();
            log.warn("[SecretExecTool] reason=secret_exec_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("secret_exec_failed");
        }
    }

    private static String readBounded(Process process) throws IOException {
        byte[] bytes = process.getInputStream().readNBytes(MAX_OUTPUT_BYTES + 1);
        if (bytes.length > MAX_OUTPUT_BYTES) return "";
        return new String(bytes, StandardCharsets.UTF_8).trim();
    }

    /** The only production ProcessBuilder leaf for governed secret execution. */
    private static Process startNativeProcess(String command) throws IOException {
        ProcessBuilder process = new ProcessBuilder("sh", "-c", command);
        process.redirectErrorStream(true);
        return process.start();
    }

    private static String escape(String value) {
        StringBuilder result = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> result.append(c);
            }
        }
        return result.toString();
    }
}
