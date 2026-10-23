package com.ouisani.aios.user.apps.omnifactory;

import java.util.Objects;

/**
 * Fail-closed boundary for the legacy WorkflowManifest launch API.
 *
 * <p>The canonical control-plane path is {@code executeCanonical}.  This
 * boundary exists only for a host that must temporarily retain the old
 * {@code executeWorkflow} entry; it must bind the complete Run/identity/
 * delegation/policy/approval decision before workspace or thread mutation.</p>
 */
@FunctionalInterface
public interface WorkflowLaunchBoundary {

    Decision preflight(Request request);

    record Request(String workflowName, int nodeCount, String missionId, String manifestDigest) {
        public Request {
            workflowName = required(workflowName, "workflowName");
            manifestDigest = required(manifestDigest, "manifestDigest");
            if (nodeCount < 0) throw new IllegalArgumentException("nodeCount must not be negative");
            missionId = missionId == null || missionId.isBlank() ? null : missionId.trim();
        }

        private static String required(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must be non-blank and unpadded");
            }
            return result;
        }
    }

    record Decision(boolean allowed, String reasonCode) {
        public Decision {
            reasonCode = reasonCode == null || reasonCode.isBlank()
                    ? (allowed ? "WORKFLOW_LAUNCH_ALLOWED" : "WORKFLOW_LAUNCH_REJECTED")
                    : reasonCode;
            if (!reasonCode.matches("[A-Za-z0-9_:-]{1,128}")) {
                throw new IllegalArgumentException("reasonCode must be a stable code");
            }
        }

        public static Decision allow() {
            return new Decision(true, "WORKFLOW_LAUNCH_ALLOWED");
        }

        public static Decision denied(String reasonCode) {
            return new Decision(false, reasonCode);
        }
    }

    /** Source-compatible legacy composition has no canonical launch facts. */
    static WorkflowLaunchBoundary deny() {
        return request -> Decision.denied("CANONICAL_WORKFLOW_LAUNCH_REQUIRED");
    }
}
