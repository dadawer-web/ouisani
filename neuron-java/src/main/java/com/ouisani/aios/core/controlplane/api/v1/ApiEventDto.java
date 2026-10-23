package com.ouisani.aios.core.controlplane.api.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Transport DTO for a control-plane event.  It contains only stable scalar
 * fields and a string payload; internal event classes and Throwables never
 * cross the API boundary.
 */
public record ApiEventDto(
        String eventId,
        String schemaVersion,
        String type,
        long sequence,
        Instant timestamp,
        String traceId,
        String organizationId,
        String executorId,
        String agentProfileId,
        String agentInstanceId,
        String resourceSpaceId,
        String missionId,
        String runId,
        String nodeId,
        String policySetId,
        String payloadType,
        Map<String, String> payload
) {
    public ApiEventDto {
        eventId = ApiV1Text.id(eventId, "eventId");
        schemaVersion = ApiV1Text.schema(schemaVersion);
        type = ApiV1Text.required(type, "event type", 128);
        if (sequence < 0) throw new IllegalArgumentException("event sequence must not be negative");
        timestamp = Objects.requireNonNull(timestamp, "event timestamp must not be null");
        traceId = ApiV1Text.optional(traceId, "traceId", 128);
        organizationId = ApiV1Text.optional(organizationId, "organizationId", 128);
        executorId = ApiV1Text.optional(executorId, "executorId", 128);
        agentProfileId = ApiV1Text.optional(agentProfileId, "agentProfileId", 128);
        agentInstanceId = ApiV1Text.optional(agentInstanceId, "agentInstanceId", 128);
        resourceSpaceId = ApiV1Text.optional(resourceSpaceId, "resourceSpaceId", 128);
        missionId = ApiV1Text.optional(missionId, "missionId", 128);
        runId = ApiV1Text.optional(runId, "runId", 128);
        nodeId = ApiV1Text.optional(nodeId, "nodeId", 128);
        policySetId = ApiV1Text.optional(policySetId, "policySetId", 128);
        payloadType = ApiV1Text.required(payloadType, "payloadType", 128);
        payload = immutablePayload(payload);
    }

    private static Map<String, String> immutablePayload(Map<String, String> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, String> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> copy.put(
                ApiV1Text.required(key, "payload key", 128),
                ApiV1Text.redact(value == null ? "" : value)));
        return Map.copyOf(copy);
    }
}
