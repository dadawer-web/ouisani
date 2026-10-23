package com.ouisani.aios.user.apps.omnifactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit boundary for the experimental external-agent Process path.
 *
 * <p>The legacy runner only knows how to build a task prompt.  It must not
 * decide whether a prompt may be written to disk or whether an external
 * executable may be started.  A composed implementation must perform the
 * canonical ActionGate/approval/digest/ledger checks before invoking the
 * supplied request.</p>
 */
@FunctionalInterface
public interface ExternalAgentExecutionBoundary {

    /** Execute one already-described external-agent operation. */
    String execute(Request request) throws Exception;

    /** No composition means no file write and no Process creation. */
    static ExternalAgentExecutionBoundary failClosed() {
        return request -> {
            throw new IllegalStateException("external_agent_requires_governed_executor");
        };
    }

    /**
     * Immutable request passed across the legacy-to-canonical boundary.
     * Secret-bearing values remain in memory for the authorized operation;
     * {@link GovernedExternalAgentTool.Input#toJson()} serializes only stable
     * fingerprints for digests and ledger-safe diagnostics.
     */
    record Request(
            String agentType,
            String command,
            String workingDir,
            int timeoutSeconds,
            Map<String, String> environment,
            String outputFormat,
            boolean usePromptFile,
            String promptFileName,
            String prompt
    ) {
        public Request {
            agentType = clean(agentType, "custom");
            command = clean(command, "");
            workingDir = requireText(workingDir, "workingDir");
            if (timeoutSeconds < 1 || timeoutSeconds > 86_400) {
                throw new IllegalArgumentException("external agent timeout is out of range");
            }
            Map<String, String> copy = new LinkedHashMap<>();
            if (environment != null) {
                environment.forEach((key, value) -> {
                    String safeKey = requireText(key, "environment key");
                    copy.put(safeKey, value == null ? "" : value);
                });
            }
            environment = Map.copyOf(copy);
            outputFormat = clean(outputFormat, "raw");
            promptFileName = clean(promptFileName, ".aios_prompt.txt");
            prompt = Objects.requireNonNull(prompt, "external agent prompt must not be null");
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
    }
}
