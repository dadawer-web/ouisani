package com.ouisani.aios.user.bin;

import java.util.Objects;

/**
 * Canonical boundary for an application entrypoint that may have a side
 * effect.  Legacy application startup does not have enough identity,
 * delegation, policy or approval context and therefore uses the deny-only
 * default until the control-plane composition injects a real boundary.
 */
@FunctionalInterface
public interface AppExecutionBoundary {

    ExecutionResult execute(Request request);

    /**
     * Fail-closed preflight used before the legacy runner prepares files,
     * mounts VFS paths, or starts any other application side effect.
     * Implementations that can authorize a request must override this method.
     */
    default ExecutionResult preflight(Request request) {
        return ExecutionResult.denied("APP_PREFLIGHT_REQUIRED");
    }

    /** Fixed request presented to the composed execution boundary. */
    record Request(String agentId, String command, String workingDir) {
        public Request {
            agentId = required(agentId, "agentId");
            command = required(command, "command");
            workingDir = required(workingDir, "workingDir");
        }

        private static String required(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must be non-blank and unpadded");
            }
            return result;
        }
    }

    /** Structured, non-sensitive result from an entrypoint boundary. */
    record ExecutionResult(boolean success, String output, String reasonCode) {
        public ExecutionResult {
            output = output == null ? "" : output;
            reasonCode = reasonCode == null || reasonCode.isBlank()
                    ? (success ? "APP_EXECUTION_SUCCEEDED" : "APP_EXECUTION_REJECTED")
                    : reasonCode;
        }

        public static ExecutionResult success(String output) {
            return new ExecutionResult(true, output, "APP_EXECUTION_SUCCEEDED");
        }

        public static ExecutionResult denied(String reasonCode) {
            return new ExecutionResult(false, "", reasonCode);
        }
    }

    /** Default for source-compatible callers that cannot provide canonical context. */
    static AppExecutionBoundary deny() {
        return new AppExecutionBoundary() {
            @Override
            public ExecutionResult execute(Request request) {
                return ExecutionResult.denied("APP_CANONICAL_EXECUTION_REQUIRED");
            }

            @Override
            public ExecutionResult preflight(Request request) {
                return ExecutionResult.denied("APP_CANONICAL_EXECUTION_REQUIRED");
            }
        };
    }
}
