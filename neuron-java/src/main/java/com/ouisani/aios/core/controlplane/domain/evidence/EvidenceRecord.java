package com.ouisani.aios.core.controlplane.domain.evidence;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/**
 * Structured lineage record.  References are nullable because a source type
 * may not exist yet; callers must not put display names or invented IDs in
 * those slots.
 */
public record EvidenceRecord(
        StableId evidenceId,
        StableId organizationId,
        StableId runId,
        StableId artifactId,
        StableId routeDecisionId,
        StableId delegationId,
        StableId policyDecisionId,
        StableId approvalId,
        StableId actionId,
        StableId agentMessageId,
        StableId memoryRefId,
        String kind,
        String summary,
        Instant createdAt,
        EvidenceStatus status,
        String gapCode,
        StableId resultId
) {

    public EvidenceRecord {
        evidenceId = Objects.requireNonNull(evidenceId, "evidence id must not be null");
        organizationId = Objects.requireNonNull(organizationId,
                "evidence organization id must not be null");
        runId = Objects.requireNonNull(runId, "evidence run id must not be null");
        kind = requiredText(kind, "evidence kind");
        summary = EvidenceSanitizer.redact(Objects.requireNonNull(summary,
                "evidence summary must not be null"));
        if (summary.length() > 2000) throw new IllegalArgumentException("evidence summary is too long");
        createdAt = Objects.requireNonNull(createdAt, "evidence createdAt must not be null");
        status = Objects.requireNonNull(status, "evidence status must not be null");
        gapCode = normalizeGapCode(gapCode);
        if (status == EvidenceStatus.EVIDENCE_GAP && gapCode == null) {
            throw new IllegalArgumentException("evidence gap must have a reason code");
        }
        if (status == EvidenceStatus.VERIFIED && gapCode != null) {
            throw new IllegalArgumentException("verified evidence must not have a gap code");
        }
    }

    /** Convenience constructor for a record whose references are already verified by the service. */
    public EvidenceRecord(StableId evidenceId, StableId organizationId, StableId runId,
                          StableId artifactId, StableId routeDecisionId, StableId delegationId,
                          StableId policyDecisionId, StableId approvalId, StableId actionId,
                          StableId agentMessageId, StableId memoryRefId, String kind,
                          String summary, Instant createdAt) {
        this(evidenceId, organizationId, runId, artifactId, routeDecisionId, delegationId,
                policyDecisionId, approvalId, actionId, agentMessageId, memoryRefId,
                kind, summary, createdAt, EvidenceStatus.VERIFIED, null, null);
    }

    /** Compatibility constructor for existing status-bearing evidence callers. */
    public EvidenceRecord(StableId evidenceId, StableId organizationId, StableId runId,
                          StableId artifactId, StableId routeDecisionId, StableId delegationId,
                          StableId policyDecisionId, StableId approvalId, StableId actionId,
                          StableId agentMessageId, StableId memoryRefId, String kind,
                          String summary, Instant createdAt, EvidenceStatus status,
                          String gapCode) {
        this(evidenceId, organizationId, runId, artifactId, routeDecisionId, delegationId,
                policyDecisionId, approvalId, actionId, agentMessageId, memoryRefId,
                kind, summary, createdAt, status, gapCode, null);
    }

    public boolean hasEvidenceGap() {
        return status == EvidenceStatus.EVIDENCE_GAP;
    }

    private static String normalizeGapCode(String value) {
        if (value == null || value.isBlank()) return null;
        String result = value.trim();
        if (!result.matches("[A-Z0-9_]{2,80}")) {
            throw new IllegalArgumentException("evidence gap code is invalid");
        }
        return result;
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
