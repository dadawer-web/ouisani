package com.ouisani.aios.core.controlplane.domain.mission;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Run has its own stable identity and never reuses a workflowId. */
public record RunRecord(
        StableId runId,
        StableId organizationId,
        StableId organizationVersionId,
        StableId missionId,
        long planVersion,
        String idempotencyKey,
        RunStatus status,
        Instant submittedAt,
        Instant updatedAt
) {
    /** Compatibility constructor for legacy rows before P2-01 migration. */
    public RunRecord(StableId runId, StableId organizationId, StableId missionId,
                     long planVersion, String idempotencyKey, RunStatus status,
                     Instant submittedAt, Instant updatedAt) {
        this(runId, organizationId, null, missionId, planVersion, idempotencyKey,
                status, submittedAt, updatedAt);
    }

    public RunRecord {
        runId = Objects.requireNonNull(runId, "run id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        // Null is accepted only when reading a pre-P2-01 legacy row.  New Run
        // creation is guarded by MissionApplicationService and always binds a
        // published OrganizationVersion.
        missionId = Objects.requireNonNull(missionId, "mission id must not be null");
        if (planVersion < 1) throw new IllegalArgumentException("run plan version must be positive");
        idempotencyKey = Objects.requireNonNull(idempotencyKey,
                "run idempotency key must not be null");
        if (idempotencyKey.isBlank() || !idempotencyKey.equals(idempotencyKey.trim())) {
            throw new IllegalArgumentException("run idempotency key is invalid");
        }
        status = Objects.requireNonNull(status, "run status must not be null");
        submittedAt = Objects.requireNonNull(submittedAt, "run submittedAt must not be null");
        updatedAt = Objects.requireNonNull(updatedAt, "run updatedAt must not be null");
    }
}
