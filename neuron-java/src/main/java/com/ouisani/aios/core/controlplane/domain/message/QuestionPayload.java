package com.ouisani.aios.core.controlplane.domain.message;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Structured question; context is expressed only as references. */
public record QuestionPayload(String question, List<StableId> contextRefs)
        implements AgentMessagePayload {

    public static final String TYPE = "question.v1";

    public QuestionPayload {
        question = TaskHandoffPayload.safeText(question, "question", 2000);
        contextRefs = refs(contextRefs);
    }

    @Override
    public String payloadType() {
        return TYPE;
    }

    private static List<StableId> refs(List<StableId> values) {
        if (values == null || values.isEmpty()) return List.of();
        LinkedHashSet<StableId> unique = new LinkedHashSet<>();
        for (StableId value : values) unique.add(Objects.requireNonNull(value,
                "question context reference must not be null"));
        return List.copyOf(unique);
    }
}
