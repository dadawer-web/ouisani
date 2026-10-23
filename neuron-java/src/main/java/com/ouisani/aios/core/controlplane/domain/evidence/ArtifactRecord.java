package com.ouisani.aios.core.controlplane.domain.evidence;

import java.util.Objects;

/** Metadata plus the last verification result; still contains no content. */
public record ArtifactRecord(
        ArtifactMetadata metadata,
        EvidenceStatus status,
        String verificationCode
) {
    public ArtifactRecord {
        metadata = Objects.requireNonNull(metadata, "artifact metadata must not be null");
        status = Objects.requireNonNull(status, "artifact status must not be null");
        verificationCode = requiredCode(verificationCode);
    }

    private static String requiredCode(String value) {
        String result = Objects.requireNonNull(value, "verification code must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException("verification code must not be blank or padded");
        }
        return result;
    }

    public boolean hasEvidenceGap() {
        return status == EvidenceStatus.EVIDENCE_GAP;
    }
}
