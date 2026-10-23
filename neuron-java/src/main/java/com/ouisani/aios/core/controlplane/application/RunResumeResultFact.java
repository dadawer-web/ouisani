package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Immutable, bounded result fact produced after a read-only Resume admission.
 * It contains references and a redacted summary only; it is not an execution
 * command and cannot represent a side-effect replay.
 */
public record RunResumeResultFact(
        StableId resultId,
        StableId resumeLeaseId,
        StableId authorizationId,
        StableId checkpointId,
        StableId organizationId,
        StableId runId,
        StableId nodeId,
        StableId actionId,
        StableId agentInstanceId,
        StableId assignmentLeaseId,
        String actionDigest,
        ResultStatus resultStatus,
        String summary,
        List<StableId> artifactRefs,
        Instant observedAt,
        String recordedBy,
        String checksum
) {

    public RunResumeResultFact {
        resultId = Objects.requireNonNull(resultId, "resume result id must not be null");
        resumeLeaseId = Objects.requireNonNull(resumeLeaseId,
                "resume result lease id must not be null");
        authorizationId = Objects.requireNonNull(authorizationId,
                "resume result authorization id must not be null");
        checkpointId = Objects.requireNonNull(checkpointId,
                "resume result checkpoint id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "resume result organization id must not be null");
        runId = Objects.requireNonNull(runId, "resume result run id must not be null");
        nodeId = Objects.requireNonNull(nodeId, "resume result node id must not be null");
        agentInstanceId = Objects.requireNonNull(agentInstanceId,
                "resume result agent instance id must not be null");
        assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId,
                "resume result assignment lease id must not be null");
        actionDigest = requiredText(actionDigest, "resume result action digest", 256);
        resultStatus = Objects.requireNonNull(resultStatus, "resume result status must not be null");
        summary = EvidenceSanitizer.redact(requiredText(summary, "resume result summary", 2000));
        artifactRefs = refs(artifactRefs);
        observedAt = Objects.requireNonNull(observedAt, "resume result observedAt must not be null");
        recordedBy = requiredText(recordedBy, "resume result recorder", 512);
        checksum = requiredText(checksum, "resume result checksum", 128);
    }

    public static RunResumeResultFact issue(StableId resultId,
                                            RunResumeLease lease,
                                            RunResumeLeaseConsumption consumption,
                                            RunCheckpoint checkpoint,
                                            ResultStatus resultStatus,
                                            String summary,
                                            List<StableId> artifactRefs,
                                            Instant observedAt,
                                            String recordedBy) {
        Objects.requireNonNull(lease, "resume result lease must not be null");
        Objects.requireNonNull(consumption, "resume result consumption must not be null");
        Objects.requireNonNull(checkpoint, "resume result checkpoint must not be null");
        String safeSummary = EvidenceSanitizer.redact(requiredText(summary,
                "resume result summary", 2000));
        List<StableId> safeRefs = refs(artifactRefs);
        String checksum = checksum(resultId, lease, consumption, checkpoint, resultStatus,
                safeSummary, safeRefs, observedAt, recordedBy);
        return new RunResumeResultFact(resultId, lease.resumeLeaseId(), lease.authorizationId(),
                lease.checkpointId(), lease.organizationId(), lease.runId(), lease.nodeId(),
                checkpoint.actionId(), lease.agentInstance().agentInstanceId(),
                lease.assignmentLease().leaseId(), lease.actionDigest(), resultStatus, safeSummary,
                safeRefs, observedAt, recordedBy, checksum);
    }

    public boolean checksumMatches() {
        String canonical = String.join("\u001f", value(resultId), value(resumeLeaseId),
                value(authorizationId), value(checkpointId), value(organizationId), value(runId),
                value(nodeId), value(actionId), value(agentInstanceId), value(assignmentLeaseId),
                value(actionDigest), resultStatus.name(), value(summary), refsCanonical(artifactRefs),
                Long.toString(observedAt.toEpochMilli()), value(recordedBy));
        return checksum.equals(digest(canonical));
    }

    private static String checksum(StableId resultId, RunResumeLease lease,
                                   RunResumeLeaseConsumption consumption,
                                   RunCheckpoint checkpoint, ResultStatus resultStatus,
                                   String summary, List<StableId> artifactRefs,
                                   Instant observedAt, String recordedBy) {
        String canonical = String.join("\u001f", value(resultId), value(lease.resumeLeaseId()),
                value(lease.authorizationId()), value(lease.checkpointId()),
                value(lease.organizationId()), value(lease.runId()), value(lease.nodeId()),
                value(checkpoint.actionId()), value(lease.agentInstance().agentInstanceId()),
                value(lease.assignmentLease().leaseId()), value(lease.actionDigest()),
                resultStatus.name(), value(summary), refsCanonical(artifactRefs),
                Long.toString(observedAt.toEpochMilli()), value(recordedBy));
        return digest(canonical);
    }

    private static List<StableId> refs(List<StableId> values) {
        List<StableId> result = values == null ? List.of() : List.copyOf(values);
        if (result.size() > 64 || result.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("resume result artifact references are invalid");
        }
        return result;
    }

    private static String refsCanonical(List<StableId> refs) {
        return refs.stream().map(StableId::value).reduce((left, right) -> left + "\u001e" + right)
                .orElse("");
    }

    private static String digest(String canonical) {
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
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    public enum ResultStatus {
        SUCCEEDED,
        FAILED
    }
}
