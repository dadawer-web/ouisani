package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Immutable fact for the boundary around one externally dispatched, read-only
 * Resume call.  DISPATCHED is a durable reservation made before the call;
 * ACKNOWLEDGED is written only after the Result fact is durable.
 */
public record RunResumeAdapterDispatchFact(
        StableId dispatchId,
        StableId resultId,
        StableId resumeLeaseId,
        StableId authorizationId,
        StableId organizationId,
        StableId runId,
        StableId checkpointId,
        StableId nodeId,
        StableId actionId,
        StableId agentInstanceId,
        StableId assignmentLeaseId,
        StableId executorId,
        String adapterType,
        String actionDigest,
        String idempotencyKey,
        Status status,
        Instant dispatchedAt,
        StableId acknowledgedResultId,
        Instant acknowledgedAt,
        String checksum
) {

    public RunResumeAdapterDispatchFact {
        dispatchId = Objects.requireNonNull(dispatchId, "dispatch id must not be null");
        resultId = Objects.requireNonNull(resultId, "dispatch result id must not be null");
        resumeLeaseId = Objects.requireNonNull(resumeLeaseId,
                "dispatch resume lease id must not be null");
        authorizationId = Objects.requireNonNull(authorizationId,
                "dispatch authorization id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "dispatch organization id must not be null");
        runId = Objects.requireNonNull(runId, "dispatch run id must not be null");
        checkpointId = Objects.requireNonNull(checkpointId, "dispatch checkpoint id must not be null");
        nodeId = Objects.requireNonNull(nodeId, "dispatch node id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "dispatch agent instance id must not be null");
        assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId,
                "dispatch assignment lease id must not be null");
        executorId = Objects.requireNonNull(executorId, "dispatch executor id must not be null");
        adapterType = requiredText(adapterType, "adapterType", 256);
        actionDigest = requiredText(actionDigest, "actionDigest", 256);
        idempotencyKey = requiredText(idempotencyKey, "idempotencyKey", 256);
        status = Objects.requireNonNull(status, "dispatch status must not be null");
        dispatchedAt = Objects.requireNonNull(dispatchedAt, "dispatchedAt must not be null");
        if (status == Status.DISPATCHED
                && (acknowledgedResultId != null || acknowledgedAt != null)) {
            throw new IllegalArgumentException("unacknowledged dispatch cannot have ack fields");
        }
        if (status == Status.ACKNOWLEDGED
                && (acknowledgedResultId == null || acknowledgedAt == null)) {
            throw new IllegalArgumentException("acknowledged dispatch needs ack fields");
        }
        checksum = requiredText(checksum, "checksum", 128);
    }

    public static RunResumeAdapterDispatchFact issue(StableId dispatchId,
                                                      StableId resultId,
                                                      RunResumeLease lease,
                                                      RunResumeLeaseConsumption consumption,
                                                      AgentAdapter.AdapterDescription description,
                                                      Instant dispatchedAt) {
        Objects.requireNonNull(lease, "resume lease must not be null");
        Objects.requireNonNull(consumption, "lease consumption must not be null");
        Objects.requireNonNull(description, "adapter description must not be null");
        if (!lease.resumeLeaseId().equals(consumption.resumeLeaseId())
                || !lease.organizationId().equals(consumption.organizationId())
                || !lease.runId().equals(consumption.runId())
                || !lease.authorizationId().equals(consumption.authorizationId())
                || !lease.agentInstance().agentInstanceId().equals(consumption.agentInstanceId())
                || !lease.assignmentLease().leaseId().equals(consumption.assignmentLeaseId())
                || !lease.actionDigest().equals(consumption.actionDigest())) {
            throw new IllegalArgumentException("dispatch admission binding mismatch");
        }
        String checksum = checksum(dispatchId, resultId, lease, consumption, description.adapterType(),
                Status.DISPATCHED, dispatchedAt, null, null);
        return new RunResumeAdapterDispatchFact(dispatchId, resultId, lease.resumeLeaseId(),
                lease.authorizationId(), lease.organizationId(), lease.runId(), lease.checkpointId(),
                lease.nodeId(), null, lease.agentInstance().agentInstanceId(),
                lease.assignmentLease().leaseId(), lease.agentInstance().executorId(),
                description.adapterType(), lease.actionDigest(), consumption.idempotencyKey(),
                Status.DISPATCHED, dispatchedAt, null, null, checksum);
    }

    public RunResumeAdapterDispatchFact acknowledge(StableId resultId, Instant at) {
        Objects.requireNonNull(resultId, "acknowledged result id must not be null");
        Objects.requireNonNull(at, "acknowledgedAt must not be null");
        if (!this.resultId.equals(resultId)) {
            throw new IllegalArgumentException("dispatch result id mismatch");
        }
        if (status == Status.ACKNOWLEDGED) {
            if (!resultId.equals(acknowledgedResultId)) {
                throw new IllegalArgumentException("dispatch acknowledgement conflict");
            }
            return this;
        }
        String nextChecksum = checksum(dispatchId, this.resultId, resumeLeaseId, authorizationId,
                organizationId, runId, checkpointId, nodeId, actionId, agentInstanceId,
                assignmentLeaseId, executorId, adapterType, actionDigest, idempotencyKey,
                Status.ACKNOWLEDGED, dispatchedAt, resultId, at);
        return new RunResumeAdapterDispatchFact(dispatchId, this.resultId, resumeLeaseId,
                authorizationId, organizationId, runId, checkpointId, nodeId, actionId,
                agentInstanceId, assignmentLeaseId, executorId, adapterType, actionDigest,
                idempotencyKey, Status.ACKNOWLEDGED, dispatchedAt, resultId, at, nextChecksum);
    }

    public boolean checksumMatches() {
        String expected = checksum(dispatchId, resultId, resumeLeaseId, authorizationId,
                organizationId, runId, checkpointId, nodeId, actionId, agentInstanceId,
                assignmentLeaseId, executorId, adapterType, actionDigest, idempotencyKey,
                status, dispatchedAt, acknowledgedResultId, acknowledgedAt);
        return checksum.equals(expected);
    }

    private static String checksum(StableId dispatchId, StableId resultId, RunResumeLease lease,
                                   RunResumeLeaseConsumption consumption, String adapterType,
                                   Status status, Instant dispatchedAt,
                                   StableId acknowledgedResultId, Instant acknowledgedAt) {
        return checksum(dispatchId, resultId, lease.resumeLeaseId(), lease.authorizationId(),
                lease.organizationId(), lease.runId(), lease.checkpointId(), lease.nodeId(), null,
                lease.agentInstance().agentInstanceId(), lease.assignmentLease().leaseId(),
                lease.agentInstance().executorId(), adapterType, lease.actionDigest(),
                consumption.idempotencyKey(), status, dispatchedAt, acknowledgedResultId,
                acknowledgedAt);
    }

    private static String checksum(StableId dispatchId, StableId resultId, StableId resumeLeaseId,
                                   StableId authorizationId, StableId organizationId, StableId runId,
                                   StableId checkpointId, StableId nodeId, StableId actionId,
                                   StableId agentInstanceId, StableId assignmentLeaseId,
                                   StableId executorId, String adapterType, String actionDigest,
                                   String idempotencyKey, Status status, Instant dispatchedAt,
                                   StableId acknowledgedResultId, Instant acknowledgedAt) {
        String canonical = String.join("|", dispatchId.value(), resultId.value(),
                resumeLeaseId.value(), authorizationId.value(), organizationId.value(), runId.value(),
                checkpointId.value(), nodeId.value(), value(actionId), agentInstanceId.value(),
                assignmentLeaseId.value(), executorId.value(), adapterType, actionDigest,
                idempotencyKey, status.name(), Long.toString(dispatchedAt.toEpochMilli()),
                value(acknowledgedResultId), acknowledgedAt == null
                        ? "" : Long.toString(acknowledgedAt.toEpochMilli()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private static String value(StableId value) {
        return value == null ? "" : value.value();
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    public enum Status {
        DISPATCHED,
        ACKNOWLEDGED
    }
}
