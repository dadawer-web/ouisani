package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;

/**
 * Redacted, stable-ID-only comparison of two organization snapshots.
 * Configuration text and credentials are intentionally not part of this DTO.
 */
public record OrganizationVersionDiff(StableId fromVersionId,
                                       StableId toVersionId,
                                       Change roles,
                                       Change profiles,
                                       Change assignments) {

    public OrganizationVersionDiff {
        fromVersionId = Objects.requireNonNull(fromVersionId);
        toVersionId = Objects.requireNonNull(toVersionId);
        roles = Objects.requireNonNull(roles);
        profiles = Objects.requireNonNull(profiles);
        assignments = Objects.requireNonNull(assignments);
    }

    public record Change(List<StableId> added,
                         List<StableId> removed,
                         List<StableId> changed) {
        public Change {
            added = List.copyOf(Objects.requireNonNull(added));
            removed = List.copyOf(Objects.requireNonNull(removed));
            changed = List.copyOf(Objects.requireNonNull(changed));
        }

        public boolean isEmpty() {
            return added.isEmpty() && removed.isEmpty() && changed.isEmpty();
        }
    }
}
