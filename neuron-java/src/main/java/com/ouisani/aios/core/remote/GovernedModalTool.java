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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Fixed Tool facade for the Modal CLI executor.
 *
 * <p>The legacy {@link ModalExecutor#execute} API remains source-compatible
 * but fails closed.  This Tool must first pass through the standard
 * GovernedToolExecutor, which supplies the one-shot process token and the
 * optional durable Action Ledger claim.</p>
 *
 * <p>Modal credentials, command arguments and working paths are sensitive;
 * the stable input JSON contains only fingerprints and the output is never
 * replayed as plaintext after a restart.</p>
 */
public final class GovernedModalTool implements Tool<GovernedModalTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedModalTool.class);

    private final ModalExecutor executor;

    public GovernedModalTool() {
        this(new ModalExecutor());
    }

    public GovernedModalTool(ModalExecutor executor) {
        this.executor = executor == null ? new ModalExecutor() : executor;
    }

    @Override
    public String name() {
        return "modal_command";
    }

    @Override
    public String description() {
        return "Execute a configured Modal function through the governed boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"config\",\"command\"],"
                + "\"properties\":{\"config\":{\"type\":\"object\"},"
                + "\"command\":{\"type\":\"string\"},\"workingDir\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("modal_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("modal_requires_governed_executor");
        try {
            return new Output(executor.executeGoverned(
                    input.config(), input.command(), input.workingDir(), token));
        } catch (RuntimeException failure) {
            log.warn("[GovernedModalTool] reason=modal_execution_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("modal_execution_failed");
        }
    }

    @Override
    public boolean replayableOutput() {
        return false;
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    /** Immutable input whose JSON contains no command, path, or credential plaintext. */
    public record Input(RemoteExecutorConfig config, String command, String workingDir)
            implements ToolInput {

        public Input {
            if (config != null) config = copyConfig(config);
            workingDir = normalize(workingDir);
        }

        @Override
        public String toJson() {
            return "{\"configDigest\":" + quote(configDigest(config))
                    + ",\"commandDigest\":" + quote(digest(command))
                    + ",\"workingDirDigest\":" + quote(digest(workingDir))
                    + ",\"commandPresent\":" + (command != null && !command.isBlank()) + "}";
        }

        private static String normalize(String value) {
            return value == null || value.isBlank() ? null : value;
        }

        private static RemoteExecutorConfig copyConfig(RemoteExecutorConfig value) {
            return new RemoteExecutorConfig(
                    value.type(), value.host(), value.port(), value.user(),
                    value.privateKeyPath(), value.knownHostsPath(), value.slurmLoginHost(),
                    value.partition(), value.timeLimitMinutes(), value.cpus(), value.gpus(),
                    value.remoteWorkDir(), value.modalAppPath(), value.modalFunctionName(),
                    value.modalTokenId(), value.modalTokenSecret(), value.modalWorkspace(),
                    value.timeoutSeconds(), Map.copyOf(new LinkedHashMap<>(value.env())));
        }

        private static String configDigest(RemoteExecutorConfig value) {
            if (value == null) return "missing";
            StringBuilder canonical = new StringBuilder();
            append(canonical, value.type());
            append(canonical, value.host());
            append(canonical, Integer.toString(value.port()));
            append(canonical, value.user());
            append(canonical, value.privateKeyPath());
            append(canonical, value.knownHostsPath());
            append(canonical, value.slurmLoginHost());
            append(canonical, value.partition());
            append(canonical, Integer.toString(value.timeLimitMinutes()));
            append(canonical, Integer.toString(value.cpus()));
            append(canonical, Integer.toString(value.gpus()));
            append(canonical, value.remoteWorkDir());
            append(canonical, value.modalAppPath());
            append(canonical, value.modalFunctionName());
            append(canonical, value.modalTokenId());
            append(canonical, value.modalTokenSecret());
            append(canonical, value.modalWorkspace());
            append(canonical, Long.toString(value.timeoutSeconds()));
            value.env().keySet().stream().sorted().forEach(key -> {
                append(canonical, key);
                append(canonical, value.env().get(key));
            });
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

    /** Immediate remote result; Modal output is sensitive and non-replayable. */
    public record Output(RemoteResult result) implements ToolOutput {
        public Output {
            if (result == null) result = RemoteResult.configError("modal_result_missing");
        }

        @Override
        public boolean success() {
            return result.success();
        }

        @Override
        public String toText() {
            return success() ? result.stdout() : "ERROR: modal_command_failed";
        }

        @Override
        public boolean sensitive() {
            return true;
        }
    }
}
