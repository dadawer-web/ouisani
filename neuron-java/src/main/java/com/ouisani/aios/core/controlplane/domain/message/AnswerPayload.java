package com.ouisani.aios.core.controlplane.domain.message;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Structured answer with metadata-only references. */
public record AnswerPayload(String answer,
                            List<StableId> artifactRefs,
                            List<StableId> memoryRefs) implements AgentMessagePayload {

    public static final String TYPE = "answer.v1";

    public AnswerPayload {
        answer = TaskHandoffPayload.safeText(answer, "answer", 2000);
        artifactRefs = refs(artifactRefs, "answer artifact reference");
        memoryRefs = refs(memoryRefs, "answer memory reference");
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
