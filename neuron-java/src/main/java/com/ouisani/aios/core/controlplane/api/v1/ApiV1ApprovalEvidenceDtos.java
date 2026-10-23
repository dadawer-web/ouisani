package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;
import java.util.List;

/**
 * Stable, metadata-only DTOs for the Local Alpha approval and evidence views.
 * Domain records are deliberately mapped at the transport boundary so policy
 * decisions, full artifact content and credentials cannot leak into JSON.
 */
public final class ApiV1ApprovalEvidenceDtos {
    private ApiV1ApprovalEvidenceDtos() {
    }

    public record Approval(
            String decisionId,
            String organizationId,
            String runId,
            String agentInstanceId,
            String actionId,
            String actionDigest,
            String parameterSummary,
            String risk,
            Instant createdAt,
            Instant expiresAt,
            String status,
            String delegationId,
            String policySetId,
            long policyVersion,
            String ruleId,
            String capability,
            String resourceSpaceId,
            String effect,
            String reason,
            String humanPrincipal,
            Instant decidedAt,
            boolean stale,
            String approvalId,
            String identityChain,
            String resourceTarget,
            String requester,
            String requiredApproverRole,
            Instant revokedAt,
            String revokedBy,
            String revocationReason,
            ApiV1RunControlDtos.ExecutionResult execution
    ) {
        public Approval {
            parameterSummary = parameterSummary == null ? "" : parameterSummary;
            status = status == null ? "UNKNOWN" : status;
            effect = effect == null ? "PENDING" : effect;
            approvalId = approvalId == null ? decisionId : approvalId;
        }

        /** Compatibility constructor for already compiled Stage 1 route code/tests. */
        public Approval(String decisionId, String organizationId, String runId,
                        String agentInstanceId, String actionId, String actionDigest,
                        String parameterSummary, String risk, Instant createdAt, Instant expiresAt,
                        String status, String delegationId, String policySetId, long policyVersion,
                        String ruleId, String capability, String resourceSpaceId, String effect,
                        String reason, String humanPrincipal, Instant decidedAt, boolean stale) {
            this(decisionId, organizationId, runId, agentInstanceId, actionId, actionDigest,
                    parameterSummary, risk, createdAt, expiresAt, status, delegationId, policySetId,
                    policyVersion, ruleId, capability, resourceSpaceId, effect, reason,
                    humanPrincipal, decidedAt, stale, decisionId, null, null, null, null,
                    null, null, null, null);
        }
    }

    public record Artifact(
            String artifactId,
            String organizationId,
            String runId,
            String producerAgentId,
            String producerExecutorId,
            String mediaType,
            String schemaVersion,
            String locationRef,
            String contentDigest,
            long size,
            Instant createdAt,
            List<String> inputRefs,
            String status,
            String verificationCode,
            String resourceSpaceId,
            String retentionPolicy
    ) {
        public Artifact {
            inputRefs = List.copyOf(inputRefs == null ? List.of() : inputRefs);
        }

        /** Compatibility constructor for the pre-replay artifact endpoint. */
        public Artifact(String artifactId, String organizationId, String runId,
                        String producerAgentId, String producerExecutorId, String mediaType,
                        String schemaVersion, String locationRef, String contentDigest,
                        long size, Instant createdAt, List<String> inputRefs, String status,
                        String verificationCode) {
            this(artifactId, organizationId, runId, producerAgentId, producerExecutorId,
                    mediaType, schemaVersion, locationRef, contentDigest, size, createdAt,
                    inputRefs, status, verificationCode, null, null);
        }
    }

    public record Evidence(
            String evidenceId,
            String organizationId,
            String runId,
            String artifactId,
            String routeDecisionId,
            String delegationId,
            String policyDecisionId,
            String approvalId,
            String actionId,
            String agentMessageId,
            String memoryRefId,
            String kind,
            String summary,
            Instant createdAt,
            String status,
            String gapCode
    ) {
    }

    public record Lineage(
            String organizationId,
            String rootArtifactId,
            List<String> references,
            List<String> missingReferences,
            String status
    ) {
        public Lineage {
            references = List.copyOf(references == null ? List.of() : references);
            missingReferences = List.copyOf(missingReferences == null
                    ? List.of() : missingReferences);
        }
    }
}
