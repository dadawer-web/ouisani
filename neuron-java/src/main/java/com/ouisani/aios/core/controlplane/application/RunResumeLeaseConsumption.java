package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/** Immutable audit fact proving one persisted Resume lease was consumed once. */
public record RunResumeLeaseConsumption(
        StableId consumptionId,
        StableId resumeLeaseId,
        StableId authorizationId,
        StableId organizationId,
        StableId runId,
        StableId agentInstanceId,
        StableId assignmentLeaseId,
        String actionDigest,
        String idempotencyKey,
        String consumedBy,
        Instant consumedAt,
        String checksum
) {

    public RunResumeLeaseConsumption {
        consumptionId = Objects.requireNonNull(consumptionId, "consumption id must not be null");
        resumeLeaseId = Objects.requireNonNull(resumeLeaseId, "resume lease id must not be null");
        authorizationId = Objects.requireNonNull(authorizationId,
                "resume authorization id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "consumption organization id must not be null");
        runId = Objects.requireNonNull(runId, "consumption run id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "consumption agent instance id must not be null");
        assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId,
                "consumption assignment lease id must not be null");
        actionDigest = requiredText(actionDigest, "consumption action digest", 256);
        idempotencyKey = requiredText(idempotencyKey, "consumption idempotency key", 256);
        consumedBy = requiredText(consumedBy, "consumed by", 512);
        consumedAt = Objects.requireNonNull(consumedAt, "consumedAt must not be null");
        checksum = requiredText(checksum, "consumption checksum", 128);
    }

    public static RunResumeLeaseConsumption issue(StableId consumptionId,
                                                   RunResumeLease lease,
                                                   String idempotencyKey,
                                                   String consumedBy,
                                                   Instant consumedAt) {
        Objects.requireNonNull(lease, "resume lease must not be null");
        String checksum = checksum(consumptionId, lease, idempotencyKey, consumedBy, consumedAt);
        return new RunResumeLeaseConsumption(consumptionId, lease.resumeLeaseId(),
                lease.authorizationId(), lease.organizationId(), lease.runId(),
                lease.agentInstance().agentInstanceId(), lease.assignmentLease().leaseId(),
                lease.actionDigest(), idempotencyKey, consumedBy, consumedAt, checksum);
    }

    public boolean checksumMatches() {
        String canonical = String.join("|", consumptionId.value(), resumeLeaseId.value(),
                authorizationId.value(), organizationId.value(), runId.value(),
                agentInstanceId.value(), assignmentLeaseId.value(), actionDigest, idempotencyKey,
                consumedBy, Long.toString(consumedAt.toEpochMilli()));
        return checksum.equals(hash(canonical));
    }

    private static String checksum(StableId consumptionId, RunResumeLease lease,
                                   String idempotencyKey, String consumedBy, Instant consumedAt) {
        String canonical = String.join("|", consumptionId.value(), lease.resumeLeaseId().value(),
                lease.authorizationId().value(), lease.organizationId().value(),
                lease.runId().value(), lease.agentInstance().agentInstanceId().value(),
                lease.assignmentLease().leaseId().value(), lease.actionDigest(), idempotencyKey,
                consumedBy, Long.toString(consumedAt.toEpochMilli()));
        return hash(canonical);
    }

    private static String hash(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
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
