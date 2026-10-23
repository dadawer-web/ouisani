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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Fixed Tool facade for reading one explicitly identified Slurm output pair. */
public final class GovernedSlurmOutputTool implements Tool<GovernedSlurmOutputTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedSlurmOutputTool.class);

    private final SlurmExecutor executor;

    public GovernedSlurmOutputTool() {
        this(new SlurmExecutor());
    }

    public GovernedSlurmOutputTool(SlurmExecutor executor) {
        this.executor = executor == null ? new SlurmExecutor() : executor;
    }

    @Override
    public String name() {
        return "slurm_output";
    }

    @Override
    public String description() {
        return "Read one configured Slurm job output through the governed boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"config\",\"jobId\"],"
                + "\"properties\":{\"config\":{\"type\":\"object\"},"
                + "\"jobId\":{\"type\":\"string\"},"
                + "\"workingDir\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("slurm_output_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("slurm_requires_governed_executor");
        try {
            return new Output(input.handle(), executor.readOutputGoverned(
                    input.config(), input.handle(), input.workingDir(), token));
        } catch (RuntimeException failure) {
            log.warn("[GovernedSlurmOutputTool] reason=slurm_output_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("slurm_output_failed");
        }
    }

    /** Output bodies are available only to the immediate authorized caller. */
    @Override
    public boolean replayableOutput() {
        return false;
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    /** Immutable output-read input; serialization contains only safe fingerprints. */
    public record Input(RemoteExecutorConfig config, RemoteJobHandle handle, String workingDir)
            implements ToolInput {
        public Input {
            if (config != null) config = copyConfig(config);
            workingDir = normalize(workingDir);
        }

        public Input(RemoteExecutorConfig config, String jobId, String workingDir) {
            this(config, new RemoteJobHandle(jobId, "slurm", 0L), workingDir);
        }

        @Override
        public String toJson() {
            String jobId = handle == null ? null : handle.jobId();
            boolean safeJobId = jobId != null && jobId.matches("\\d+");
            return "{\"configDigest\":" + quote(configDigest(config))
                    + ",\"jobIdDigest\":" + quote(digest(jobId))
                    + ",\"jobIdValid\":" + safeJobId
                    + ",\"workingDirDigest\":" + quote(digest(workingDir))
                    + ",\"submittedAt\":"
                    + (handle == null ? 0L : handle.submittedAt()) + "}";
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
                return "sha256:" + HexFormat.of().formatHex(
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

    /** Structured immediate output; durable summaries omit the body as sensitive. */
    public record Output(RemoteJobHandle handle, RemoteResult result) implements ToolOutput {
        public Output {
            if (handle == null) throw new IllegalArgumentException("slurm job handle required");
            if (result == null) throw new IllegalArgumentException("slurm output result required");
        }

        @Override
        public boolean success() {
            return result.success();
        }

        @Override
        public String toText() {
            return "{\"jobId\":\"" + escape(handle.jobId())
                    + "\",\"stdout\":" + quote(result.stdout())
                    + ",\"stderr\":" + quote(result.stderr())
                    + ",\"success\":" + result.success()
                    + ",\"durationMs\":" + result.durationMs() + "}";
        }

        @Override
        public boolean sensitive() {
            return true;
        }

        private static String escape(String value) {
            return value == null ? "" : value.replace("\\", "\\\\")
                    .replace("\"", "\\\"");
        }

        private static String quote(String value) {
            return "\"" + escape(value) + "\"";
        }
    }
}
