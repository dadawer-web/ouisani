package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;
import java.util.List;

/** Stable metadata-only DTOs for Resume/Assignment Lease reconciliation. */
public final class ApiV1ResumeLeaseDtos {

    private ApiV1ResumeLeaseDtos() {
    }

    /** No lease body, parameter, credential, or exception text crosses this boundary. */
    public record LeaseStatus(
            String resumeLeaseId,
            String authorizationId,
            String agentInstanceId,
            String assignmentLeaseId,
            String previousAssignmentLeaseId,
            String executorId,
            String status,
            Instant issuedAt,
            Instant expiresAt,
            String invalidationId,
            String invalidationReasonCode,
            Instant invalidatedAt,
            String approvalStatus,
            String policyDecisionEffect,
            boolean approvalCanConsume,
            String approvalIneligibilityReason) {

        public LeaseStatus {
            resumeLeaseId = ApiV1Text.id(resumeLeaseId, "resumeLeaseId");
            authorizationId = ApiV1Text.id(authorizationId, "authorizationId");
            agentInstanceId = ApiV1Text.id(agentInstanceId, "agentInstanceId");
            assignmentLeaseId = ApiV1Text.id(assignmentLeaseId, "assignmentLeaseId");
            previousAssignmentLeaseId = ApiV1Text.id(previousAssignmentLeaseId,
                    "previousAssignmentLeaseId");
            executorId = ApiV1Text.id(executorId, "executorId");
            status = ApiV1Text.code(status, "status");
            approvalStatus = ApiV1Text.code(approvalStatus, "approvalStatus");
            policyDecisionEffect = ApiV1Text.code(policyDecisionEffect,
                    "policyDecisionEffect");
            if (issuedAt == null || expiresAt == null) {
                throw new IllegalArgumentException("lease timestamps must not be null");
            }
            invalidationId = ApiV1Text.optional(invalidationId, "invalidationId", 128);
            invalidationReasonCode = ApiV1Text.optional(invalidationReasonCode,
                    "invalidationReasonCode", 128);
            if (invalidationId == null) {
                if (invalidationReasonCode != null || invalidatedAt != null) {
                    throw new IllegalArgumentException("invalidation metadata is incomplete");
                }
            } else if (invalidationReasonCode == null || invalidatedAt == null) {
                throw new IllegalArgumentException("invalidation metadata is incomplete");
            }
            if (approvalCanConsume && approvalIneligibilityReason != null) {
                throw new IllegalArgumentException(
                        "eligible approval cannot have an ineligibility reason");
            }
            if (!approvalCanConsume
                    && ApiV1Text.optional(approvalIneligibilityReason,
                    "approvalIneligibilityReason", 128) == null) {
                throw new IllegalArgumentException(
                        "ineligible approval needs an ineligibility reason");
            }
        }
    }

    public record LeasePage(
            String organizationId,
            String runId,
            String runStatus,
            List<LeaseStatus> items) {
        public LeasePage {
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            runId = ApiV1Text.id(runId, "runId");
            runStatus = ApiV1Text.required(runStatus, "runStatus", 64);
            items = List.copyOf(items == null ? List.of() : items);
        }
    }
}
