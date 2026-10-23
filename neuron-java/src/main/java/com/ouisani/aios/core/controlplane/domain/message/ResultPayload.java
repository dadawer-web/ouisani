package com.ouisani.aios.core.controlplane.domain.message;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Structured result with metadata-only output references. */
public record ResultPayload(String status,
                            String summary,
                            List<StableId> artifactRefs,
                            List<StableId> memoryRefs) implements AgentMessagePayload {

    public static final String TYPE = "result.v1";

    public ResultPayload {
        status = TaskHandoffPayload.safeText(status, "result status", 64).toUpperCase(Locale.ROOT);
        if (!List.of("SUCCEEDED", "FAILED", "BLOCKED", "CANCELLED").contains(status)) {
            throw new IllegalArgumentException("result status is unsupported");
        }
        summary = TaskHandoffPayload.safeText(summary, "result summary", 2000);
        artifactRefs = refs(artifactRefs, "result artifact reference");
        memoryRefs = refs(memoryRefs, "result memory reference");
    }

    @Override
    public String payloadType() {
        return TYPE;
    }

    private static List<StableId> refs(List<StableId> values, String field) {
        if (values == null || values.isEmpty()) return List.of();
        LinkedHashSet<StableId> unique = new LinkedHashSet<>();
        for (StableId value : values) unique.add(Objects.requireNonNull(value, field + " must not be null"));
        return List.copyOf(unique);
    }
}
