package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;
import java.util.List;

/** Stable metadata-only DTOs for explicit Resume dispatch reconciliation. */
public final class ApiV1ResumeDtos {

    private ApiV1ResumeDtos() {
    }

    /**
     * No parameter body, secret, exception text, or adapter response payload
     * crosses the API boundary.
     */
    public record DispatchStatus(
            String dispatchId,
            String resultId,
            String resumeLeaseId,
            String checkpointId,
            String nodeId,
            String agentInstanceId,
            String executorId,
            String adapterType,
            String actionDigest,
            String status,
            Instant dispatchedAt,
            Instant acknowledgedAt,
            String resolutionId,
            String resolutionReason,
            String resolvedBy,
            Instant resolvedAt,
            String evidenceId,
            String evidenceStatus,
            String evidenceGapCode,
            boolean requiresExternalConfirmation) {
    }

    /** Page envelope that keeps the persisted Run status visible beside dispatch state. */
    public record DispatchPage(
            String organizationId,
            String runId,
            String runStatus,
            List<DispatchStatus> items,
            String nextCursor,
            boolean hasMore) {
        public DispatchPage {
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            runId = ApiV1Text.id(runId, "runId");
            runStatus = ApiV1Text.required(runStatus, "runStatus", 64);
            items = List.copyOf(items == null ? List.of() : items);
            nextCursor = ApiV1Text.optional(nextCursor, "nextCursor", 512);
            if (hasMore && nextCursor == null) {
                throw new IllegalArgumentException("hasMore pages must provide nextCursor");
            }
            if (!hasMore && nextCursor != null) {
                throw new IllegalArgumentException("final page must not provide nextCursor");
            }
        }
    }
}
