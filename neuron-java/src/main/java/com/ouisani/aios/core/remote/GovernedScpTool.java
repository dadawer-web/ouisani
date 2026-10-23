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
 * Fixed Tool facade for SCP upload/download.
 *
 * <p>The legacy {@link ScpFileTransfer} API remains source-compatible but is
 * fail-closed.  A caller must submit this fixed Tool to the normal
 * {@code GovernedToolExecutor}; only then does the one-shot token reach the
 * SCP process leaf.</p>
 *
 * <p>Paths, connection details and transfer output are sensitive.  The input
 * JSON therefore contains only stable fingerprints, and the durable Action
 * Ledger never replays the result body after a restart.</p>
 */
public final class GovernedScpTool implements Tool<GovernedScpTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedScpTool.class);

    private final ScpFileTransfer transfer;

    public GovernedScpTool() {
        this(new ScpFileTransfer());
    }

    public GovernedScpTool(ScpFileTransfer transfer) {
        this.transfer = transfer == null ? new ScpFileTransfer() : transfer;
    }

    @Override
    public String name() {
        return "scp_transfer";
    }

    @Override
    public String description() {
        return "Transfer a file or directory through the governed SCP boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"operation\",\"config\",\"localPath\",\"remotePath\"],"
                + "\"properties\":{\"operation\":{\"enum\":[\"upload\",\"download\"]},"
                + "\"config\":{\"type\":\"object\"},\"localPath\":{\"type\":\"string\"},"
                + "\"remotePath\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("scp_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("scp_requires_governed_executor");
        try {
            RemoteResult result = switch (input.operation()) {
                case "upload" -> transfer.uploadGoverned(
                        input.config(), input.localPath(), input.remotePath(), token);
                case "download" -> transfer.downloadGoverned(
                        input.config(), input.remotePath(), input.localPath(), token);
                default -> RemoteResult.configError("scp_operation_invalid");
            };
            return new Output(result);
        } catch (RuntimeException failure) {
            log.warn("[GovernedScpTool] reason=scp_execution_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("scp_execution_failed");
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

    /** Immutable transfer input; its serialized form contains no path or credential plaintext. */
    public record Input(String operation, RemoteExecutorConfig config,
                        String localPath, String remotePath) implements ToolInput {

        public Input {
            operation = operation == null ? "" : operation.trim().toLowerCase(java.util.Locale.ROOT);
            if (config != null) config = copyConfig(config);
            localPath = normalize(localPath);
            remotePath = normalize(remotePath);
        }

        public static Input upload(RemoteExecutorConfig config, String localPath, String remotePath) {
            return new Input("upload", config, localPath, remotePath);
        }

        public static Input download(RemoteExecutorConfig config, String remotePath, String localPath) {
            return new Input("download", config, localPath, remotePath);
        }

        @Override
        public String toJson() {
            return "{\"operation\":" + quote(operation)
                    + ",\"configDigest\":" + quote(configDigest(config))
                    + ",\"localPathDigest\":" + quote(digest(localPath))
                    + ",\"remotePathDigest\":" + quote(digest(remotePath))
                    + ",\"pathsPresent\":" + (localPath != null && remotePath != null) + "}";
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

    /** Immediate result; remote content is not a durable replay value. */
    public record Output(RemoteResult result) implements ToolOutput {
        public Output {
            if (result == null) result = RemoteResult.configError("scp_result_missing");
        }

        @Override
        public boolean success() {
            return result.success();
        }

        @Override
        public String toText() {
            return success() ? result.stdout() : "ERROR: scp_transfer_failed";
        }

        @Override
        public boolean sensitive() {
            return true;
        }
    }
}
