package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Durable proof that a human explicitly re-authorized a read-only checkpoint.
 *
 * <p>This is a gate, not an execution token: it never starts an adapter, does
 * not revive a lease, and does not make a side-effect checkpoint replayable.</p>
 */
public record RunResumeAuthorization(
        StableId authorizationId,
        StableId organizationId,
        StableId runId,
        StableId checkpointId,
        StableId nodeId,
        StableId agentInstanceId,
        StableId actionId,
        String actionDigest,
        StableId delegationId,
        PolicySetRef policySet,
        String capability,
        ResourceSpaceRef resourceSpace,
        StableId approvalId,
        RunCheckpoint.Replayability replayability,
        String authorizedBy,
        Instant issuedAt,
        Instant expiresAt,
        String checksum
) {

    public RunResumeAuthorization {
        authorizationId = Objects.requireNonNull(authorizationId,
                "resume authorization id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "resume authorization organization id must not be null");
        runId = Objects.requireNonNull(runId, "resume authorization run id must not be null");
        checkpointId = Objects.requireNonNull(checkpointId,
                "resume authorization checkpoint id must not be null");
        nodeId = Objects.requireNonNull(nodeId, "resume authorization node id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "resume authorization agent instance id must not be null");
        actionId = Objects.requireNonNull(actionId, "resume authorization action id must not be null");
        actionDigest = requiredText(actionDigest, "resume authorization action digest", 256);
        delegationId = Objects.requireNonNull(delegationId,
                "resume authorization delegation id must not be null");
        policySet = Objects.requireNonNull(policySet, "resume authorization policy must not be null");
        capability = requiredText(capability, "resume authorization capability", 512);
        resourceSpace = Objects.requireNonNull(resourceSpace,
                "resume authorization resource space must not be null");
        approvalId = Objects.requireNonNull(approvalId,
                "resume authorization approval id must not be null");
        replayability = Objects.requireNonNull(replayability,
                "resume authorization replayability must not be null");
        if (replayability != RunCheckpoint.Replayability.READ_ONLY_REUSABLE) {
            throw new IllegalArgumentException(
                    "only read-only checkpoints may receive a resume authorization");
        }
        authorizedBy = requiredText(authorizedBy, "resume authorization actor", 512);
        issuedAt = Objects.requireNonNull(issuedAt, "resume authorization issuedAt must not be null");
        expiresAt = Objects.requireNonNull(expiresAt,
                "resume authorization expiresAt must not be null");
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("resume authorization expiry must be after issue time");
        }
        checksum = requiredText(checksum, "resume authorization checksum", 256);
    }

    public static RunResumeAuthorization issue(StableId authorizationId,
                                               StableId organizationId,
                                               StableId runId,
                                               StableId checkpointId,
                                               StableId nodeId,
                                               StableId agentInstanceId,
                                               StableId actionId,
                                               String actionDigest,
                                               StableId delegationId,
                                               PolicySetRef policySet,
                                               String capability,
                                               ResourceSpaceRef resourceSpace,
                                               StableId approvalId,
                                               RunCheckpoint.Replayability replayability,
                                               String authorizedBy,
                                               Instant issuedAt,
                                               Instant expiresAt) {
        String checksum = checksum(authorizationId, organizationId, runId, checkpointId, nodeId,
                agentInstanceId, actionId, actionDigest, delegationId, policySet, capability,
                resourceSpace, approvalId, replayability, authorizedBy, issuedAt, expiresAt);
        return new RunResumeAuthorization(authorizationId, organizationId, runId, checkpointId,
                nodeId, agentInstanceId, actionId, actionDigest, delegationId, policySet,
                capability, resourceSpace, approvalId, replayability, authorizedBy, issuedAt,
                expiresAt, checksum);
    }

    public boolean checksumMatches() {
        return checksum.equals(checksum(authorizationId, organizationId, runId, checkpointId, nodeId,
                agentInstanceId, actionId, actionDigest, delegationId, policySet, capability,
                resourceSpace, approvalId, replayability, authorizedBy, issuedAt, expiresAt));
    }

    public boolean activeAt(Instant at) {
        return at != null && !at.isBefore(issuedAt) && at.isBefore(expiresAt)
                && checksumMatches();
    }

    public static String checksum(StableId authorizationId, StableId organizationId,
                                  StableId runId, StableId checkpointId, StableId nodeId,
                                  StableId agentInstanceId, StableId actionId, String actionDigest,
                                  StableId delegationId, PolicySetRef policySet, String capability,
                                  ResourceSpaceRef resourceSpace, StableId approvalId,
                                  RunCheckpoint.Replayability replayability, String authorizedBy,
                                  Instant issuedAt, Instant expiresAt) {
        String canonical = String.join("\u001f", value(authorizationId), value(organizationId),
                value(runId), value(checkpointId), value(nodeId), value(agentInstanceId),
                value(actionId), value(actionDigest), value(delegationId),
                policySet.policySetId().value(), Long.toString(policySet.version()),
                value(capability), resourceSpace.resourceSpaceId().value(), value(approvalId),
                replayability.name(), value(authorizedBy), Long.toString(issuedAt.toEpochMilli()),
                Long.toString(expiresAt.toEpochMilli()));
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String value(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String requiredText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }
}
