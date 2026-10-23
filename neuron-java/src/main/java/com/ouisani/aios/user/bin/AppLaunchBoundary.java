package com.ouisani.aios.user.bin;

import java.util.Map;
import java.util.Objects;

/**
 * Canonical boundary for the application-manager launch transaction.
 *
 * <p>Launching an app changes the workspace, VFS mounts and scheduler state,
 * so it needs a boundary separate from the later entrypoint execution.  The
 * source-compatible default is deny-only; a host must inject a decision
 * backed by its canonical Run/identity/delegation/policy/approval context.</p>
 */
@FunctionalInterface
public interface AppLaunchBoundary {

    Decision preflight(LaunchRequest request);

    /** Stable, non-secret launch facts bound before any launch side effect. */
    record LaunchRequest(
            String appName,
            int spawnCount,
            int tokenBudget,
            String entrypoint,
            Map<String, String> mounts,
            String manifestDigest) {
        public LaunchRequest {
            appName = required(appName, "appName");
            entrypoint = required(entrypoint, "entrypoint");
            manifestDigest = required(manifestDigest, "manifestDigest");
            if (spawnCount <= 0) {
                throw new IllegalArgumentException("spawnCount must be positive");
            }
            if (tokenBudget < 0) {
                throw new IllegalArgumentException("tokenBudget must not be negative");
            }
            mounts = Map.copyOf(Objects.requireNonNull(mounts, "mounts must not be null"));
        }

        private static String required(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must be non-blank and unpadded");
            }
            return result;
        }
    }

    /** Structured, non-sensitive decision returned by the launch boundary. */
    record Decision(boolean allowed, String reasonCode) {
        public Decision {
            reasonCode = reasonCode == null || reasonCode.isBlank()
                    ? (allowed ? "APP_LAUNCH_ALLOWED" : "APP_LAUNCH_REJECTED")
                    : reasonCode;
            if (!reasonCode.matches("[A-Za-z0-9_:-]{1,128}")) {
                throw new IllegalArgumentException("reasonCode must be a stable code");
            }
        }

        public static Decision allow() {
            return new Decision(true, "APP_LAUNCH_ALLOWED");
        }

        public static Decision denied(String reasonCode) {
            return new Decision(false, reasonCode);
        }
    }

    /** Default for legacy callers that cannot provide canonical launch facts. */
    static AppLaunchBoundary deny() {
        return request -> Decision.denied("APP_CANONICAL_LAUNCH_REQUIRED");
    }
}
