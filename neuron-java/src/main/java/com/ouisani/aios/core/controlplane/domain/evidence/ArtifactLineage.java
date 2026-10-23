package com.ouisani.aios.core.controlplane.domain.evidence;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;

/** Read-only lineage result; unresolved references are explicit gaps. */
public record ArtifactLineage(
        StableId organizationId,
        StableId rootArtifactId,
        List<StableId> references,
        List<StableId> missingReferences,
        EvidenceStatus status
) {
    public ArtifactLineage {
        organizationId = Objects.requireNonNull(organizationId);
        rootArtifactId = Objects.requireNonNull(rootArtifactId);
        references = references == null ? List.of() : List.copyOf(references);
        missingReferences = missingReferences == null ? List.of() : List.copyOf(missingReferences);
        status = Objects.requireNonNull(status);
        if (status == EvidenceStatus.VERIFIED && !missingReferences.isEmpty()) {
            throw new IllegalArgumentException("verified lineage cannot contain missing references");
        }
        if (status == EvidenceStatus.EVIDENCE_GAP && missingReferences.isEmpty()) {
            throw new IllegalArgumentException("lineage gap must name a missing reference");
        }
    }

    public boolean hasEvidenceGap() {
        return status == EvidenceStatus.EVIDENCE_GAP;
    }
}
