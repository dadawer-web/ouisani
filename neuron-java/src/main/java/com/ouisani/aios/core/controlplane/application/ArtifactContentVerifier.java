package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;

import java.util.Objects;

/** Port to the ResourceSpace/Artifact Connector; it never returns content to SQLite. */
@FunctionalInterface
public interface ArtifactContentVerifier {

    Verification verify(ArtifactMetadata metadata);

    record Verification(EvidenceStatus status, String code) {
        public Verification {
            status = Objects.requireNonNull(status, "verification status must not be null");
            code = Objects.requireNonNull(code, "verification code must not be null");
            if (code.isBlank() || !code.equals(code.trim())) {
                throw new IllegalArgumentException("verification code must not be blank or padded");
            }
        }

        public boolean verified() {
            return status == EvidenceStatus.VERIFIED;
        }

        public static Verification verifiedResult() {
            return new Verification(EvidenceStatus.VERIFIED, "CONTENT_VERIFIED");
        }

        public static Verification gap(String code) {
            return new Verification(EvidenceStatus.EVIDENCE_GAP, code);
        }
    }
}
