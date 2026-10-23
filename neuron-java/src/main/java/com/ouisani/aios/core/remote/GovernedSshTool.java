package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/**
 * Fixed Tool facade for SSH execution.  Provider-specific connection details
 * stay inside this adapter; Mission/Application code only supplies a fixed
 * Tool, canonical ActionEnvelope and the normal GovernedToolExecutor.
 */
public final class GovernedSshTool implements Tool<GovernedSshTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedSshTool.class);

    private final SshExecutor executor;

    public GovernedSshTool() {
        this(new SshExecutor());
    }

    public GovernedSshTool(SshExecutor executor) {
        this.executor = executor == null ? new SshExecutor() : executor;
    }

    @Override
    public String name() {
        return "ssh_command";
    }

    @Override
    public String description() {
        return "Execute a bounded SSH command through the governed control-plane boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"config\",\"command\"],"
                + "\"properties\":{\"config\":{\"type\":\"object\"},"
                + "\"command\":{\"type\":\"string\"},"
                + "\"workingDir\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("ssh_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("ssh_requires_governed_executor");
        try {
            return new Output(executor.executeGoverned(
                    input.config(), input.command(), input.workingDir(), token));
        } catch (RuntimeException failure) {
            log.warn("[GovernedSshTool] reason=ssh_execution_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("ssh_execution_failed");
        }
    }

    /** Remote stdout/stderr may contain credentials; do not replay it from the Ledger. */
    @Override
    public boolean replayableOutput() {
        return false;
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    /** Immutable input whose JSON contains fingerprints, never private key or command plaintext. */
    public record Input(RemoteExecutorConfig config, String command, String workingDir)
            implements ToolInput {
        public Input {
            workingDir = workingDir == null || workingDir.isBlank() ? null : workingDir;
        }

        @Override
        public String toJson() {
            return "{\"configDigest\":" + quote(configDigest(config))
                    + ",\"commandDigest\":" + quote(digest(command))
                    + ",\"workingDirDigest\":" + quote(digest(workingDir))
                    + ",\"commandPresent\":" + (command != null && !command.isBlank()) + "}";
        }

        private static String configDigest(RemoteExecutorConfig config) {
            if (config == null) return "missing";
            StringBuilder canonical = new StringBuilder();
            append(canonical, config.type());
            append(canonical, config.host());
            append(canonical, Integer.toString(config.sshPort()));
            append(canonical, config.user());
            append(canonical, config.privateKeyPath());
            append(canonical, config.knownHostsPath());
            append(canonical, config.remoteWorkDir());
            append(canonical, Long.toString(config.timeoutSeconds()));
            if (config.env() != null) {
                config.env().keySet().stream().sorted().forEach(key -> {
                    append(canonical, key);
                    append(canonical, config.env().get(key));
                });
            }
            return digest(canonical.toString());
        }

        private static void append(StringBuilder builder, String value) {
            String normalized = value == null ? "" : value;
            builder.append(normalized.length()).append(':').append(normalized);
        }

        private static String digest(String value) {
            if (value == null) return "missing";
            try {
                return "sha256:" + java.util.HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(value.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 is unavailable", e);
            }
        }

        private static String quote(String value) {
            return value == null ? "null" : "\"" + value.replace("\\", "\\\\")
                    .replace("\"", "\\\"") + "\"";
        }
    }

    /** Immediate result keeps the normal RemoteResult shape but is never durable plaintext. */
    public record Output(RemoteResult result) implements ToolOutput {
        public Output {
            if (result == null) result = RemoteResult.configError("ssh_result_missing");
        }

        @Override
        public boolean success() {
            return result.success();
        }

        @Override
        public String toText() {
            return success() ? result.stdout() : "ERROR: ssh_command_failed";
        }

        @Override
        public boolean sensitive() {
            return true;
        }
    }
}
