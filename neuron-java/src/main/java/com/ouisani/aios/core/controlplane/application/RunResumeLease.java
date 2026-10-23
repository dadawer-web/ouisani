package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Durable one-shot assignment issued only after a read-only Resume
 * authorization.  It is a control fact, not an instruction to start an
 * Adapter; execution and consumption are intentionally owned by a later
 * runtime slice.
 */
public record RunResumeLease(
        StableId resumeLeaseId,
        StableId authorizationId,
        StableId organizationId,
        StableId runId,
        StableId checkpointId,
        StableId nodeId,
        StableId previousAgentInstanceId,
        StableId previousAssignmentLeaseId,
        AgentInstanceRef agentInstance,
        AssignmentLease assignmentLease,
        String capability,
        ResourceSpaceRef resourceSpace,
        PolicySetRef policySet,
        StableId delegationId,
        StableId approvalId,
        String actionDigest,
        Status status,
        Instant issuedAt,
        String checksum
) {

    public RunResumeLease {
        resumeLeaseId = Objects.requireNonNull(resumeLeaseId, "resume lease id must not be null");
        authorizationId = Objects.requireNonNull(authorizationId,
                "resume authorization id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "resume lease organization id must not be null");
        runId = Objects.requireNonNull(runId, "resume lease run id must not be null");
        checkpointId = Objects.requireNonNull(checkpointId,
                "resume lease checkpoint id must not be null");
        nodeId = Objects.requireNonNull(nodeId, "resume lease node id must not be null");
        previousAgentInstanceId = Objects.requireNonNull(previousAgentInstanceId,
                "previous agent instance id must not be null");
        previousAssignmentLeaseId = Objects.requireNonNull(previousAssignmentLeaseId,
                "previous assignment lease id must not be null");
        agentInstance = Objects.requireNonNull(agentInstance, "resume agent instance must not be null");
        assignmentLease = Objects.requireNonNull(assignmentLease, "resume assignment lease must not be null");
        capability = requiredText(capability, "resume lease capability", 512);
        resourceSpace = Objects.requireNonNull(resourceSpace, "resume lease resource space must not be null");
        policySet = Objects.requireNonNull(policySet, "resume lease policy must not be null");
        delegationId = Objects.requireNonNull(delegationId, "resume lease delegation id must not be null");
        approvalId = Objects.requireNonNull(approvalId, "resume lease approval id must not be null");
        actionDigest = requiredText(actionDigest, "resume lease action digest", 256);
        status = Objects.requireNonNull(status, "resume lease status must not be null");
        issuedAt = Objects.requireNonNull(issuedAt, "resume lease issuedAt must not be null");
        checksum = requiredText(checksum, "resume lease checksum", 128);
        if (!runId.equals(agentInstance.runId()) || !runId.equals(assignmentLease.runId())) {
            throw new IllegalArgumentException("resume lease identities must share the Run");
        }
        if (!issuedAt.equals(assignmentLease.issuedAt())) {
            throw new IllegalArgumentException("resume lease issuedAt must match assignment lease");
        }
        if (status == Status.ISSUED && !assignmentLease.expiresAt().isAfter(issuedAt)) {
            throw new IllegalArgumentException("issued resume lease must have a future expiry");
        }
        if (agentInstance.agentInstanceId().equals(previousAgentInstanceId)) {
            throw new IllegalArgumentException("resume must issue a new agent instance identity");
        }
        if (assignmentLease.leaseId().equals(previousAssignmentLeaseId)) {
            throw new IllegalArgumentException("resume must issue a new assignment lease identity");
        }
    }

    public static RunResumeLease issue(StableId resumeLeaseId,
                                       RunResumeAuthorization authorization,
                                       StableId previousAssignmentLeaseId,
                                       AgentInstanceRef agentInstance,
                                       AssignmentLease assignmentLease,
                                       Instant issuedAt) {
        Objects.requireNonNull(authorization, "resume authorization must not be null");
        Objects.requireNonNull(issuedAt, "resume lease issue time must not be null");
        if (!assignmentLease.expiresAt().isAfter(issuedAt)
                || assignmentLease.expiresAt().isAfter(authorization.expiresAt())) {
            throw new IllegalArgumentException("resume lease must fit authorization TTL");
        }
        String checksum = checksum(resumeLeaseId, authorization, previousAssignmentLeaseId,
                agentInstance, assignmentLease, issuedAt, Status.ISSUED);
        return new RunResumeLease(resumeLeaseId, authorization.authorizationId(),
                authorization.organizationId(), authorization.runId(), authorization.checkpointId(),
                authorization.nodeId(), authorization.agentInstanceId(), previousAssignmentLeaseId,
                agentInstance, assignmentLease, authorization.capability(), authorization.resourceSpace(),
                authorization.policySet(), authorization.delegationId(), authorization.approvalId(),
                authorization.actionDigest(), Status.ISSUED, issuedAt, checksum);
    }

    public boolean activeAt(Instant instant) {
        Objects.requireNonNull(instant, "resume lease check time must not be null");
        return status == Status.ISSUED && assignmentLease.isValidAt(instant)
                && !instant.isBefore(issuedAt);
    }

    public boolean checksumMatches() {
        return checksum.equals(checksum(resumeLeaseId, authorizationId, organizationId, runId,
                checkpointId, nodeId, previousAgentInstanceId, previousAssignmentLeaseId,
                agentInstance, assignmentLease, capability, resourceSpace, policySet, delegationId,
                approvalId, actionDigest, issuedAt, status));
    }

    /** Returns the same lease fact with one terminal state and a new checksum. */
    public RunResumeLease withStatus(Status nextStatus) {
        Objects.requireNonNull(nextStatus, "next resume lease status must not be null");
        if (nextStatus == status) return this;
        if (status != Status.ISSUED || nextStatus == Status.ISSUED) {
            throw new IllegalStateException("resume lease state transition is not allowed");
        }
        String nextChecksum = checksum(resumeLeaseId, authorizationId, organizationId, runId,
                checkpointId, nodeId, previousAgentInstanceId, previousAssignmentLeaseId,
                agentInstance, assignmentLease, capability, resourceSpace, policySet,
                delegationId, approvalId, actionDigest, issuedAt, nextStatus);
        return new RunResumeLease(resumeLeaseId, authorizationId, organizationId, runId,
                checkpointId, nodeId, previousAgentInstanceId, previousAssignmentLeaseId,
                agentInstance, assignmentLease, capability, resourceSpace, policySet,
                delegationId, approvalId, actionDigest, nextStatus, issuedAt, nextChecksum);
    }

    private static String checksum(StableId resumeLeaseId,
                                   RunResumeAuthorization authorization,
                                   StableId previousAssignmentLeaseId,
                                   AgentInstanceRef agentInstance,
                                   AssignmentLease assignmentLease,
                                   Instant issuedAt,
                                   Status status) {
        return checksum(resumeLeaseId, authorization.authorizationId(), authorization.organizationId(),
                authorization.runId(), authorization.checkpointId(), authorization.nodeId(),
                authorization.agentInstanceId(), previousAssignmentLeaseId, agentInstance,
                assignmentLease, authorization.capability(), authorization.resourceSpace(),
                authorization.policySet(), authorization.delegationId(), authorization.approvalId(),
                authorization.actionDigest(), issuedAt, status);
    }

    private static String checksum(StableId resumeLeaseId, StableId authorizationId,
                                   StableId organizationId, StableId runId, StableId checkpointId,
                                   StableId nodeId, StableId previousAgentInstanceId,
                                   StableId previousAssignmentLeaseId, AgentInstanceRef agentInstance,
                                   AssignmentLease assignmentLease, String capability,
                                   ResourceSpaceRef resourceSpace, PolicySetRef policySet,
                                   StableId delegationId, StableId approvalId, String actionDigest,
                                   Instant issuedAt, Status status) {
        String canonical = String.join("|", resumeLeaseId.value(), authorizationId.value(),
                organizationId.value(), runId.value(), checkpointId.value(), nodeId.value(),
                previousAgentInstanceId.value(), previousAssignmentLeaseId.value(),
                agentInstance.agentInstanceId().value(), agentInstance.runId().value(),
                agentInstance.agentProfileId().value(), agentInstance.roleId().value(),
                agentInstance.executorId().value(), assignmentLease.leaseId().value(),
                assignmentLease.assignmentId().value(), assignmentLease.runId().value(),
                Long.toString(assignmentLease.issuedAt().toEpochMilli()),
                Long.toString(assignmentLease.expiresAt().toEpochMilli()), capability,
                resourceSpace.resourceSpaceId().value(), policySet.policySetId().value(),
                Long.toString(policySet.version()), delegationId.value(), approvalId.value(),
                actionDigest, Long.toString(issuedAt.toEpochMilli()), status.name());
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

    public enum Status {
        ISSUED,
        CONSUMED,
        REVOKED,
        EXPIRED
    }
}
