package com.ouisani.aios.sdk.v1.conformance;

import com.ouisani.aios.sdk.v1.StableId;

import java.util.List;
import java.util.Objects;

/** Result returned by a target-specific black-box negative or recovery probe. */
public record ConformanceProbeResult(
        boolean passed,
        String detail,
        List<StableId> evidenceRefs
) {
    public ConformanceProbeResult {
        detail = Objects.requireNonNull(detail, "probe detail must not be null");
        if (detail.isBlank() || !detail.equals(detail.trim())) {
            throw new IllegalArgumentException("probe detail must be non-blank and unpadded");
        }
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
    }

    public static ConformanceProbeResult pass(String detail, StableId... refs) {
        return new ConformanceProbeResult(true, detail, refs == null ? List.of() : List.of(refs));
    }

    public static ConformanceProbeResult fail(String detail) {
        return new ConformanceProbeResult(false, detail, List.of());
    }
}
