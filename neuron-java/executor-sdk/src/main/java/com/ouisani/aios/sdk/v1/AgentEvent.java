package com.ouisani.aios.sdk.v1;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Ordered, structured event emitted by an AgentRunner. */
public record AgentEvent(
        SchemaVersion schemaVersion,
        StableId eventId,
        long sequence,
        Instant timestamp,
        StableId traceId,
        StableId organizationId,
        StableId executorId,
        StableId agentProfileId,
        StableId agentInstanceId,
        StableId resourceSpaceId,
        StableId missionId,
        StableId runId,
        StableId nodeId,
        StableId nodeRunId,
        StableId delegationId,
        StableId policyDecisionId,
        StableId approvalId,
        RunState state,
        EventKind kind,
        String message,
        ActionRequest actionRequest,
        StableId resultRef,
        StructuredError error
) {
    public enum EventKind {
        STARTED,
        PROGRESS,
        ACTION_REQUEST,
        RESULT,
        ERROR,
        CANCEL_REQUESTED,
        CANCEL_CONFIRMED,
        CHECKPOINT,
        RESUME
    }

    public AgentEvent {
        schemaVersion = java.util.Objects.requireNonNull(schemaVersion, "event schema version must not be null");
        if (!schemaVersion.isV1()) throw new IllegalArgumentException("only v1 events are supported");
        eventId = java.util.Objects.requireNonNull(eventId, "event id must not be null");
        if (sequence < 1) throw new IllegalArgumentException("event sequence must be positive");
        timestamp = java.util.Objects.requireNonNull(timestamp, "event timestamp must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "event trace id must not be null");
        organizationId = java.util.Objects.requireNonNull(organizationId, "event organization id must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "event executor id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "event run id must not be null");
        state = java.util.Objects.requireNonNull(state, "event state must not be null");
        kind = java.util.Objects.requireNonNull(kind, "event kind must not be null");
        if (message != null) {
            message = SdkValidation.redact(SdkValidation.text(message, "event message"));
            if (message.length() > 2048) throw new IllegalArgumentException("event message is too long");
        }
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", schemaVersion.wireValue());
        result.put("eventId", eventId.value());
        result.put("type", "agent.adapter.event");
        result.put("sequence", sequence);
        result.put("timestamp", timestamp.toString());
        result.put("traceId", traceId.value());
        result.put("organizationId", organizationId.value());
        result.put("executorId", executorId.value());
        putId(result, "agentProfileId", agentProfileId);
        putId(result, "agentInstanceId", agentInstanceId);
        putId(result, "resourceSpaceId", resourceSpaceId);
        putId(result, "missionId", missionId);
        result.put("runId", runId.value());
        putId(result, "nodeId", nodeId);
        putId(result, "nodeRunId", nodeRunId);
        putId(result, "delegationId", delegationId);
        putId(result, "policyDecisionId", policyDecisionId);
        putId(result, "approvalId", approvalId);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", kind.name());
        payload.put("state", state.name());
        if (message != null) payload.put("message", message);
        if (actionRequest != null) payload.put("actionRequest", actionRequest.toWire());
        if (resultRef != null) payload.put("resultRef", resultRef.value());
        if (error != null) payload.put("error", error.toWire());
        result.put("payload", Map.copyOf(payload));
        return Map.copyOf(result);
    }

    private static void putId(Map<String, Object> target, String name, StableId value) {
        if (value != null) target.put(name, value.value());
    }
}
