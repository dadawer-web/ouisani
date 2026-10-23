package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Immutable proof that a not-yet-consumed Resume lease was invalidated at a
 * process boundary.  The lease row is also updated to REVOKED; this fact
 * preserves the reason and the exact replacement identity for audit/query.
 */
public record RunResumeLeaseInvalidationFact(
        StableId invalidationId,
        StableId resumeLeaseId,
        StableId authorizationId,
        StableId organizationId,
        StableId runId,
        StableId agentInstanceId,
        StableId assignmentLeaseId,
        StableId previousAssignmentLeaseId,
        RunResumeLease.Status previousStatus,
        RunResumeLease.Status effectiveStatus,
        String reasonCode,
        Instant invalidatedAt,
        String checksum
) {

    public RunResumeLeaseInvalidationFact {
        invalidationId = Objects.requireNonNull(invalidationId, "invalidation id must not be null");
        resumeLeaseId = Objects.requireNonNull(resumeLeaseId, "resume lease id must not be null");
        authorizationId = Objects.requireNonNull(authorizationId,
                "authorization id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "organization id must not be null");
        runId = Objects.requireNonNull(runId, "run id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "agent instance id must not be null");
        assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId,
                "assignment lease id must not be null");
        previousAssignmentLeaseId = Objects.requireNonNull(previousAssignmentLeaseId,
                "previous assignment lease id must not be null");
        previousStatus = Objects.requireNonNull(previousStatus, "previous status must not be null");
        effectiveStatus = Objects.requireNonNull(effectiveStatus, "effective status must not be null");
        reasonCode = requiredText(reasonCode, "reasonCode", 128);
        invalidatedAt = Objects.requireNonNull(invalidatedAt, "invalidatedAt must not be null");
        checksum = requiredText(checksum, "checksum", 128);
        if (previousStatus != RunResumeLease.Status.ISSUED
                || effectiveStatus != RunResumeLease.Status.REVOKED) {
            throw new IllegalArgumentException("only an issued lease can be invalidated as revoked");
        }
        if (!"PROCESS_RESTART".equals(reasonCode)) {
            throw new IllegalArgumentException("unsupported resume lease invalidation reason");
        }
    }

    public static RunResumeLeaseInvalidationFact fromIssuedLease(RunResumeLease lease,
                                                                  Instant invalidatedAt) {
        Objects.requireNonNull(lease, "resume lease must not be null");
        Objects.requireNonNull(invalidatedAt, "invalidatedAt must not be null");
        if (lease.status() != RunResumeLease.Status.ISSUED) {
            throw new IllegalArgumentException("only an issued lease can be invalidated");
        }
        StableId invalidationId = new StableId("resume-lease-invalidation-"
                + shortDigest(lease.resumeLeaseId().value()));
        String checksum = checksum(invalidationId, lease, invalidatedAt);
        return new RunResumeLeaseInvalidationFact(invalidationId, lease.resumeLeaseId(),
                lease.authorizationId(), lease.organizationId(), lease.runId(),
                lease.agentInstance().agentInstanceId(), lease.assignmentLease().leaseId(),
                lease.previousAssignmentLeaseId(), RunResumeLease.Status.ISSUED,
                RunResumeLease.Status.REVOKED, "PROCESS_RESTART", invalidatedAt, checksum);
    }

    public boolean checksumMatches() {
        String expected = checksum(invalidationId, resumeLeaseId, authorizationId, organizationId,
                runId, agentInstanceId, assignmentLeaseId, previousAssignmentLeaseId,
                previousStatus, effectiveStatus, reasonCode, invalidatedAt);
        return checksum.equals(expected);
    }

    private static String checksum(StableId invalidationId, RunResumeLease lease,
                                   Instant invalidatedAt) {
        return checksum(invalidationId, lease.resumeLeaseId(), lease.authorizationId(),
                lease.organizationId(), lease.runId(), lease.agentInstance().agentInstanceId(),
                lease.assignmentLease().leaseId(), lease.previousAssignmentLeaseId(),
                RunResumeLease.Status.ISSUED, RunResumeLease.Status.REVOKED,
                "PROCESS_RESTART", invalidatedAt);
    }

    private static String checksum(StableId invalidationId, StableId resumeLeaseId,
                                   StableId authorizationId, StableId organizationId,
                                   StableId runId, StableId agentInstanceId,
                                   StableId assignmentLeaseId, StableId previousAssignmentLeaseId,
                                   RunResumeLease.Status previousStatus,
                                   RunResumeLease.Status effectiveStatus, String reasonCode,
                                   Instant invalidatedAt) {
        String canonical = String.join("|", invalidationId.value(), resumeLeaseId.value(),
                authorizationId.value(), organizationId.value(), runId.value(),
                agentInstanceId.value(), assignmentLeaseId.value(),
                previousAssignmentLeaseId.value(), previousStatus.name(), effectiveStatus.name(),
                reasonCode, Long.toString(invalidatedAt.toEpochMilli()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String shortDigest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
