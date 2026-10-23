package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/** Immutable operator fact that prevents retrying an externally ambiguous dispatch. */
public record RunResumeAdapterDispatchResolutionFact(
        StableId resolutionId,
        StableId dispatchId,
        StableId resultId,
        StableId resumeLeaseId,
        StableId organizationId,
        StableId runId,
        Status status,
        String reason,
        String resolvedBy,
        Instant resolvedAt,
        String checksum
) {

    public RunResumeAdapterDispatchResolutionFact {
        resolutionId = Objects.requireNonNull(resolutionId, "resolution id must not be null");
        dispatchId = Objects.requireNonNull(dispatchId, "resolution dispatch id must not be null");
        resultId = Objects.requireNonNull(resultId, "resolution result id must not be null");
        resumeLeaseId = Objects.requireNonNull(resumeLeaseId,
                "resolution resume lease id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "resolution organization id must not be null");
        runId = Objects.requireNonNull(runId, "resolution run id must not be null");
        status = Objects.requireNonNull(status, "resolution status must not be null");
        if (status != Status.IN_DOUBT) {
            throw new IllegalArgumentException("unsupported dispatch resolution status");
        }
        reason = sanitizedRequired(reason, "reason", 1000);
        resolvedBy = requiredText(resolvedBy, "resolvedBy", 512);
        resolvedAt = Objects.requireNonNull(resolvedAt, "resolvedAt must not be null");
        checksum = requiredText(checksum, "checksum", 128);
    }

    public static RunResumeAdapterDispatchResolutionFact markInDoubt(
            StableId resolutionId, RunResumeAdapterDispatchFact dispatch,
            String reason, String resolvedBy, Instant resolvedAt) {
        Objects.requireNonNull(dispatch, "dispatch must not be null");
        if (dispatch.status() != RunResumeAdapterDispatchFact.Status.DISPATCHED) {
            throw new IllegalArgumentException("only an unacknowledged dispatch can be in doubt");
        }
        String safeReason = sanitizedRequired(reason, "reason", 1000);
        String checksum = checksum(resolutionId, dispatch, safeReason, resolvedBy, resolvedAt);
        return new RunResumeAdapterDispatchResolutionFact(resolutionId, dispatch.dispatchId(),
                dispatch.resultId(), dispatch.resumeLeaseId(), dispatch.organizationId(),
                dispatch.runId(), Status.IN_DOUBT, safeReason, resolvedBy, resolvedAt, checksum);
    }

    public boolean checksumMatches() {
        return checksum.equals(checksum(resolutionId, dispatchId, resultId, resumeLeaseId,
                organizationId, runId, status, reason, resolvedBy, resolvedAt));
    }

    private static String checksum(StableId resolutionId, RunResumeAdapterDispatchFact dispatch,
                                   String reason, String resolvedBy, Instant resolvedAt) {
        return checksum(resolutionId, dispatch.dispatchId(), dispatch.resultId(),
                dispatch.resumeLeaseId(), dispatch.organizationId(), dispatch.runId(),
                Status.IN_DOUBT, reason, resolvedBy, resolvedAt);
    }

    private static String checksum(StableId resolutionId, StableId dispatchId, StableId resultId,
                                   StableId resumeLeaseId, StableId organizationId, StableId runId,
                                   Status status, String reason, String resolvedBy,
                                   Instant resolvedAt) {
        String canonical = String.join("|", resolutionId.value(), dispatchId.value(),
                resultId.value(), resumeLeaseId.value(), organizationId.value(), runId.value(),
                status.name(), reason, resolvedBy, Long.toString(resolvedAt.toEpochMilli()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private static String sanitizedRequired(String value, String field, int maxLength) {
        return requiredText(EvidenceSanitizer.redact(value), field, maxLength);
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    public enum Status {
        IN_DOUBT
    }
}
