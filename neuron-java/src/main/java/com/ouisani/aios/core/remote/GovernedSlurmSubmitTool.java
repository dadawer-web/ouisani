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
 * Fixed Tool facade for submitting one Slurm batch job.
 *
 * <p>The legacy {@link SlurmExecutor#submit} and {@link SlurmExecutor#execute}
 * methods remain source-compatible but fail closed.  This Tool is the only
 * submission composition that can cross the {@code sbatch} boundary: the
 * normal {@code GovernedToolExecutor} supplies the ActionGate decision,
 * durable Action Ledger claim and one-shot process token first.</p>
 *
 * <p>The input JSON is intentionally a fingerprint-only representation.  The
 * command, working directory, connection paths and environment values are
 * never copied into the action summary or log output.  The returned job id is
 * a bounded Slurm identifier and is safe to replay as a submission reference;
 * polling, cancellation, output retrieval and cleanup remain separate
 * migration slices.</p>
 */
public final class GovernedSlurmSubmitTool implements Tool<GovernedSlurmSubmitTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedSlurmSubmitTool.class);

    private final SlurmExecutor executor;

    public GovernedSlurmSubmitTool() {
        this(new SlurmExecutor());
    }

    public GovernedSlurmSubmitTool(SlurmExecutor executor) {
        this.executor = executor == null ? new SlurmExecutor() : executor;
    }

    @Override
    public String name() {
        return "slurm_submit";
    }

    @Override
    public String description() {
        return "Submit one configured Slurm batch job through the governed boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"config\",\"command\"],"
                + "\"properties\":{\"config\":{\"type\":\"object\"},"
                + "\"command\":{\"type\":\"string\"},\"workingDir\":{\"type\":\"string\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("slurm_submit_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("slurm_requires_governed_executor");
        try {
            return new Output(executor.submitGoverned(
                    input.config(), input.command(), input.workingDir(), token));
        } catch (RuntimeException failure) {
            log.warn("[GovernedSlurmSubmitTool] reason=slurm_submit_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("slurm_submit_failed");
        }
    }

    /** A numeric Slurm job reference has no remote output body to redact. */
    @Override
    public boolean replayableOutput() {
        return true;
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    /** Immutable submission input; serialization contains only stable fingerprints. */
    public record Input(RemoteExecutorConfig config, String command, String workingDir)
            implements ToolInput {

        public Input {
            if (config != null) config = copyConfig(config);
            command = normalize(command);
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

    /** Stable, non-sensitive submission reference. */
    public record Output(RemoteJobHandle handle) implements ToolOutput {
        public Output {
            if (handle == null) throw new IllegalArgumentException("slurm job handle required");
        }

        @Override
        public boolean success() {
            return true;
        }

        @Override
        public String toText() {
            return "{\"jobId\":\"" + handle.jobId()
                    + "\",\"executorType\":\"" + handle.executorType()
                    + "\",\"submittedAt\":" + handle.submittedAt() + "}";
        }
    }
}
