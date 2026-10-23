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

/** Fixed read-only Tool facade for one explicit Slurm status query. */
public final class GovernedSlurmPollTool implements Tool<GovernedSlurmPollTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedSlurmPollTool.class);

    private final SlurmExecutor executor;

    public GovernedSlurmPollTool() {
        this(new SlurmExecutor());
    }

    public GovernedSlurmPollTool(SlurmExecutor executor) {
        this.executor = executor == null ? new SlurmExecutor() : executor;
    }

    @Override
    public String name() {
        return "slurm_poll";
    }

    @Override
    public String description() {
        return "Read one configured Slurm job status through the governed boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"config\",\"jobId\"],"
                + "\"properties\":{\"config\":{\"type\":\"object\"},"
                + "\"jobId\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("slurm_poll_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("slurm_requires_governed_executor");
        try {
            return new Output(executor.pollGoverned(input.config(), input.handle(), token));
        } catch (RuntimeException failure) {
            log.warn("[GovernedSlurmPollTool] reason=slurm_poll_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("slurm_poll_failed");
        }
    }

    @Override
    public boolean replayableOutput() {
        return true;
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    /** Immutable status query input; no credential, command or path plaintext is serialized. */
    public record Input(RemoteExecutorConfig config, RemoteJobHandle handle) implements ToolInput {
        public Input {
            if (config != null) config = copyConfig(config);
        }

        public Input(RemoteExecutorConfig config, String jobId) {
            this(config, new RemoteJobHandle(jobId, "slurm", 0L));
        }

        @Override
        public String toJson() {
            String jobId = handle == null ? null : handle.jobId();
            return "{\"configDigest\":" + quote(configDigest(config))
                    + ",\"jobId\":" + quote(jobId)
                    + ",\"submittedAt\":"
                    + (handle == null ? 0L : handle.submittedAt()) + "}";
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

    /** Stable status DTO; it contains no command output or credential material. */
    public record Output(RemoteJobSnapshot snapshot) implements ToolOutput {
        public Output {
            if (snapshot == null) throw new IllegalArgumentException("slurm snapshot required");
        }

        @Override
        public boolean success() {
            return snapshot.status() != RemoteJobStatus.UNKNOWN;
        }

        @Override
        public String toText() {
            return "{\"jobId\":\"" + snapshot.handle().jobId()
                    + "\",\"status\":\"" + snapshot.status().name()
                    + "\",\"elapsedMs\":" + snapshot.elapsedMs() + "}";
        }
    }
}
