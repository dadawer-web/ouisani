package com.ouisani.aios.core.controlplane.domain.evidence;

/** Verification state of metadata and lineage, never a claim about missing content. */
public enum EvidenceStatus {
    VERIFIED,
    EVIDENCE_GAP
}
