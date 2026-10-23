package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;

/** Explainable, deterministic result metadata for one routing attempt. */
public record ExecutorRouteExplanation(
        StableId decisionId,
        String rulesVersion,
        List<ExecutorCandidateExplanation> candidates
) {

    public ExecutorRouteExplanation {
        decisionId = Objects.requireNonNull(decisionId, "decision id must not be null");
        rulesVersion = Objects.requireNonNull(rulesVersion, "routing rules version must not be null");
        if (rulesVersion.isBlank() || !rulesVersion.equals(rulesVersion.trim())) {
            throw new IllegalArgumentException("routing rules version must not be blank or padded");
        }
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }
}
