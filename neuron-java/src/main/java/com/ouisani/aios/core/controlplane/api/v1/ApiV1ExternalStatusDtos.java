package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;

/** Stable DTO for one explicit external status observation. */
public final class ApiV1ExternalStatusDtos {

    private ApiV1ExternalStatusDtos() {
    }

    /**
     * Metadata only: no response body, exception, credential or provider
     * object crosses the v1 boundary.
     */
    public record Result(
            String outcome,
            String organizationId,
            String runId,
            String dispatchId,
            String status,
            Instant observedAt,
            String errorCode,
            boolean requiresManualResolution) {

        public Result {
            outcome = ApiV1Text.code(outcome, "outcome");
            organizationId = ApiV1Text.id(organizationId, "organizationId");
            runId = ApiV1Text.id(runId, "runId");
            dispatchId = ApiV1Text.id(dispatchId, "dispatchId");
            status = ApiV1Text.code(status, "status");
            if (observedAt == null) throw new IllegalArgumentException("observedAt must not be null");
            errorCode = ApiV1Text.optional(errorCode, "errorCode", 128);
            if ("UNKNOWN".equals(status) && !requiresManualResolution) {
                throw new IllegalArgumentException("UNKNOWN status needs manual resolution");
            }
        }
    }
}
