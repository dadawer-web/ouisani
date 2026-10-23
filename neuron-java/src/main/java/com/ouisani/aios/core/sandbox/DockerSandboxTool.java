package com.ouisani.aios.core.sandbox;

import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;

/**
 * Governed Tool facade for the experimental Docker sandbox.
 *
 * <p>The provider itself remains usable as a {@link SandboxProvider} for
 * compatibility, but that raw entry is fail-closed.  Only this fixed Tool can
 * pass the one-shot marker supplied by {@code GovernedToolExecutor} to the
 * real Docker process leaf.</p>
 */
public final class DockerSandboxTool implements Tool<DockerSandboxTool.Input> {

    private final DockerSandboxProvider provider;

    public DockerSandboxTool(DockerSandboxProvider provider) {
        this.provider = java.util.Objects.requireNonNull(provider, "provider");
    }

    @Override
    public String name() {
        return "docker_sandbox";
    }

    @Override
    public String description() {
        return "Execute a bounded script in the experimental Docker sandbox";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"required\":[\"code\"]}";
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public ToolOutput call(Input input, ToolContext context) {
        if (input == null || input.code() == null || input.code().isBlank()) {
            return ToolOutput.fail("docker_code_required");
        }
        try {
            String output = provider.executeCodeGoverned(input.code(), input.entrypoint(),
                    context == null ? null : context.governedExecutionToken());
            return ToolOutput.ok(output);
        } catch (SecurityException e) {
            return ToolOutput.fail("docker_sandbox_requires_governed_executor");
        } catch (Exception e) {
            return ToolOutput.fail("docker_sandbox_execution_failed");
        }
    }

    /** Stable, minimal input DTO; code is not included in log/error summaries. */
    public record Input(String code, String entrypoint) implements ToolInput {
        @Override
        public String toJson() {
            String safeCode = code == null ? "" : code
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\r", "\\r")
                    .replace("\n", "\\n");
            String safeEntrypoint = entrypoint == null ? "" : entrypoint
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"");
            return "{\"code\":\"" + safeCode + "\",\"entrypoint\":\""
                    + safeEntrypoint + "\"}";
        }
    }
}
