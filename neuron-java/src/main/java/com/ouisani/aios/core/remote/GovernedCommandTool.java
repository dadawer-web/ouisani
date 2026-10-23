package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fixed Tool facade for the local Process leaf used by remote backends.
 *
 * <p>The command is not a governance context. The caller must first pass this
 * fixed Tool through {@code GovernedToolExecutor}; the executor injects the
 * one-shot token and the durable Action Ledger claim before {@link #call} can
 * reach {@link DefaultCommandRunner#runGoverned}.</p>
 *
 * <p>Command output is sensitive by default because an arbitrary remote/local
 * command can print credentials. The immediate authorized caller receives the
 * result, while the durable ledger stores only a safe omission marker and the
 * result is not replayed as plaintext after restart.</p>
 */
public final class GovernedCommandTool implements Tool<GovernedCommandTool.Input> {

    private static final Logger log = LoggerFactory.getLogger(GovernedCommandTool.class);

    private final DefaultCommandRunner runner;

    public GovernedCommandTool() {
        this(DefaultCommandRunner.INSTANCE);
    }

    public GovernedCommandTool(DefaultCommandRunner runner) {
        this.runner = runner == null ? DefaultCommandRunner.INSTANCE : runner;
    }

    @Override
    public String name() {
        return "remote_command";
    }

    @Override
    public String description() {
        return "Execute a fixed command through the governed control-plane boundary";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"command\"],"
                + "\"properties\":{\"command\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},"
                + "\"env\":{\"type\":\"object\"},\"workingDir\":{\"type\":\"string\"},"
                + "\"timeoutSeconds\":{\"type\":\"integer\"}}}";
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null) return ToolOutput.fail("command_input_missing");
        GovernedExecutionToken token = context == null ? null : context.governedExecutionToken();
        if (token == null) return ToolOutput.fail("remote_command_requires_governed_executor");
        try {
            CommandRunner.CommandResult result = runner.runGoverned(
                    input.command(), input.env(), input.workingDirFile(),
                    input.timeoutSeconds(), token);
            return new Output(result);
        } catch (RuntimeException failure) {
            log.warn("[GovernedCommandTool] reason=command_execution_failed class={}",
                    failure.getClass().getSimpleName());
            return ToolOutput.fail("command_execution_failed");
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

    /** Immutable, deterministic command input; environment keys are sorted in {@link #toJson()}. */
    public record Input(List<String> command, Map<String, String> env,
                        String workingDir, long timeoutSeconds) implements ToolInput {
        private static final long DEFAULT_TIMEOUT_SECONDS = 600L;

        public Input {
            if (command == null) command = List.of();
            command = List.copyOf(command);
            if (env == null) env = Map.of();
            else env = Map.copyOf(new LinkedHashMap<>(env));
            workingDir = workingDir == null || workingDir.isBlank() ? null : workingDir;
        }

        public Input(List<String> command, Map<String, String> env,
                     String workingDir) {
            this(command, env, workingDir, DEFAULT_TIMEOUT_SECONDS);
        }

        public Input(List<String> command, Map<String, String> env,
                     long timeoutSeconds) {
            this(command, env, null, timeoutSeconds);
        }

        File workingDirFile() {
            return workingDir == null ? null : new File(workingDir);
        }

        @Override
        public String toJson() {
            StringBuilder json = new StringBuilder("{\"command\":[");
            for (int i = 0; i < command.size(); i++) {
                if (i > 0) json.append(',');
                json.append(quote(command.get(i)));
            }
            json.append("],\"env\":{");
            env.keySet().stream().sorted().forEach(new java.util.function.Consumer<>() {
                private boolean first = true;

                @Override
                public void accept(String key) {
                    if (!first) json.append(',');
                    first = false;
                    json.append(quote(key)).append(':').append(quote(env.get(key)));
                }
            });
            json.append("},\"workingDir\":").append(quote(workingDir))
                    .append(",\"timeoutSeconds\":").append(timeoutSeconds).append('}');
            return json.toString();
        }

        private static String quote(String value) {
            if (value == null) return "null";
            return "\"" + value.replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\r", "\\r")
                    .replace("\n", "\\n") + "\"";
        }
    }

    /** Immediate result; marked sensitive so the durable boundary omits its body. */
    public record Output(CommandRunner.CommandResult result) implements ToolOutput {
        public Output {
            if (result == null) result = new CommandRunner.CommandResult(-1, "", "command_result_missing", false);
        }

        @Override
        public boolean success() {
            return result.exitCode() == 0 && !result.timedOut();
        }

        @Override
        public String toText() {
            if (success()) return result.stdout();
            if (result.timedOut()) return "ERROR: command_timed_out";
            return "ERROR: command_failed";
        }

        @Override
        public boolean sensitive() {
            return true;
        }
    }
}
