package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.List;
import java.util.Objects;

/**
 * Stable, non-sensitive explanation for one assignment considered by the
 * capability router.  It deliberately contains reason codes rather than
 * provider or credential details.
 */
public record ExecutorCandidateExplanation(
        StableId assignmentId,
        StableId executorId,
        int priority,
        ExecutorRoutingFacts facts,
        Status status,
        List<String> reasonCodes
) {

    public ExecutorCandidateExplanation {
        assignmentId = Objects.requireNonNull(assignmentId, "assignment id must not be null");
        executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        if (priority < 0) throw new IllegalArgumentException("candidate priority must not be negative");
        facts = Objects.requireNonNull(facts, "candidate routing facts must not be null");
        status = Objects.requireNonNull(status, "candidate status must not be null");
        reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
        for (String reason : reasonCodes) {
            if (reason == null || reason.isBlank() || !reason.equals(reason.trim())
                    || !reason.matches("[A-Z0-9_:-]{1,160}")) {
                throw new IllegalArgumentException("candidate reason must be a stable code");
            }
        }
        if (status == Status.ELIGIBLE && !reasonCodes.contains("ELIGIBLE")) {
            throw new IllegalArgumentException("eligible candidate needs ELIGIBLE reason");
        }
        if (status == Status.REJECTED && reasonCodes.isEmpty()) {
            throw new IllegalArgumentException("rejected candidate needs a reason");
        }
    }

    public enum Status {
        ELIGIBLE,
        REJECTED
    }
}
