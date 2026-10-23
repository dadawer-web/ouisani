package com.ouisani.aios.sdk.v1;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Verifiable governance declaration, never an arbitrary maturity string. */
public record GovernanceDeclaration(
        GovernanceLevel declaredLevel,
        VerificationStatus verificationStatus,
        VerificationMethod verificationMethod,
        Set<EvidenceCode> evidenceCodes,
        List<StableId> evidenceRefs
) {
    public enum VerificationStatus { UNVERIFIED, VERIFIED }

    public enum VerificationMethod { NONE, NEURON_CONFORMANCE_V1 }

    public enum EvidenceCode {
        IDENTITY_BOUND,
        EVENTS_OBSERVED,
        RESULT_BOUND,
        LEASE_ENFORCED,
        CANCEL_CONFIRMED,
        ACTION_GATE,
        ACTION_LEDGER,
        AUDIT_EVIDENCE,
        CHECKPOINT_VERIFIED,
        RESUME_REAUTHENTICATED
    }

    public GovernanceDeclaration {
        declaredLevel = java.util.Objects.requireNonNull(declaredLevel, "governance level must not be null");
        verificationStatus = java.util.Objects.requireNonNull(verificationStatus,
                "verification status must not be null");
        verificationMethod = java.util.Objects.requireNonNull(verificationMethod,
                "verification method must not be null");
        evidenceCodes = SdkValidation.set(evidenceCodes, "evidence codes");
        evidenceRefs = SdkValidation.list(evidenceRefs, "evidence refs");
        if (verificationStatus == VerificationStatus.VERIFIED
                && (verificationMethod == VerificationMethod.NONE || evidenceRefs.isEmpty())) {
            throw new IllegalArgumentException("verified governance needs method and evidence refs");
        }
        if (verificationStatus == VerificationStatus.UNVERIFIED
                && verificationMethod != VerificationMethod.NONE) {
            throw new IllegalArgumentException("unverified governance must use NONE method");
        }
        if (declaredLevel.ordinal() >= GovernanceLevel.MANAGED.ordinal()
                && !evidenceCodes.contains(EvidenceCode.LEASE_ENFORCED)) {
            throw new IllegalArgumentException("managed governance needs lease evidence");
        }
        if (declaredLevel == GovernanceLevel.GOVERNED
                && (!evidenceCodes.contains(EvidenceCode.ACTION_GATE)
                || !evidenceCodes.contains(EvidenceCode.ACTION_LEDGER)
                || !evidenceCodes.contains(EvidenceCode.AUDIT_EVIDENCE))) {
            throw new IllegalArgumentException("governed governance needs gate, ledger and audit evidence");
        }
        if (declaredLevel == GovernanceLevel.RECOVERABLE
                && (!evidenceCodes.contains(EvidenceCode.CHECKPOINT_VERIFIED)
                || !evidenceCodes.contains(EvidenceCode.RESUME_REAUTHENTICATED))) {
            throw new IllegalArgumentException("recoverable governance needs checkpoint and resume evidence");
        }
    }

    public static GovernanceDeclaration unverified(GovernanceLevel level, Set<EvidenceCode> evidence) {
        return new GovernanceDeclaration(level, VerificationStatus.UNVERIFIED,
                VerificationMethod.NONE, evidence, List.of());
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("declaredLevel", declaredLevel.name());
        result.put("verificationStatus", verificationStatus.name());
        result.put("verificationMethod", verificationMethod.name());
        result.put("evidenceCodes", evidenceCodes.stream().map(Enum::name).sorted().toList());
        result.put("evidenceRefs", evidenceRefs.stream().map(StableId::value).sorted().toList());
        return Map.copyOf(result);
    }
}
