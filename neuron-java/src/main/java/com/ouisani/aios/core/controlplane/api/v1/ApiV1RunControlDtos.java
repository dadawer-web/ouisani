package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;
import java.util.List;

/**
 * Stable transport DTOs for the Local Alpha Run Control surface.
 *
 * <p>These records deliberately contain only identifiers, bounded summaries
 * and lease metadata.  Domain records and adapter instances are not exposed
 * to the browser.</p>
 */
public final class ApiV1RunControlDtos {
    private ApiV1RunControlDtos() {
    }

    public record Node(
            String nodeId,
            String status,
            String agentProfileId,
            String executorId,
            String agentInstanceId,
            String assignmentLeaseId,
            String policyLeaseId,
            Instant leaseExpiresAt,
            String actionDigest,
            String risk
    ) {
    }

    public record RunDetail(
            String runId,
            String organizationId,
            String missionId,
            long planVersion,
            String status,
            Instant submittedAt,
            Instant updatedAt,
            String resourceSpaceId,
            String policySetId,
            long policyVersion,
            String budgetStatus,
            String currentActionDigest,
            String timelineCursor,
            List<Node> nodes,
            List<String> artifactRefs,
            String reasonCode
    ) {
        public RunDetail {
            nodes = List.copyOf(nodes == null ? List.of() : nodes);
            artifactRefs = List.copyOf(artifactRefs == null ? List.of() : artifactRefs);
            budgetStatus = budgetStatus == null || budgetStatus.isBlank()
                    ? "UNKNOWN" : budgetStatus;
        }
    }

    public record ControlResult(
            String outcome,
            String reasonCode,
            String message,
            RunDetail run
    ) {
    }

    /** Stable response for the canonical, operator-requested Resume command. */
    public record ResumeResult(
            String outcome,
            String reasonCode,
            String operationId,
            List<ResumeAction> actions,
            String newAgentInstanceId,
            String newExecutionLeaseId
    ) {
        public ResumeResult {
            actions = List.copyOf(actions == null ? List.of() : actions);
        }
    }

    public record ResumeAction(
            String actionId,
            String disposition,
            String oldActionDigest,
            String resultRef,
            String oldPolicyDecisionId,
            String oldApprovalId
    ) {
    }

    public record CheckpointSummary(
            String checkpointId,
            String nodeId,
            String replayability,
            String actionId,
            String actionDigest,
            String summary,
            Instant createdAt,
            boolean checksumVerified,
            boolean schemaSupported
    ) {
    }

    /** Stable response for a canonical Executor replacement command. */
    public record ReplacementResult(
            String outcome,
            String reasonCode,
            String message,
            String replacementId,
            String oldAgentInstanceId,
            String oldExecutorId,
            String newAgentInstanceId,
            String newExecutorId,
            String newExecutionLeaseId,
            String newDelegationId,
            String evidenceId
    ) {
    }

    public record RouteResult(
            String outcome,
            String reasonCode,
            String message,
            Node node
    ) {
    }

    public record ExecutionResult(
            String status,
            String code,
            String message,
            String decisionId,
            String adapterStatus,
            String summary,
            List<String> artifactIds,
            boolean idempotent,
            String resultId
    ) {
        public ExecutionResult {
            artifactIds = List.copyOf(artifactIds == null ? List.of() : artifactIds);
            summary = summary == null ? "" : summary;
        }
    }
}
