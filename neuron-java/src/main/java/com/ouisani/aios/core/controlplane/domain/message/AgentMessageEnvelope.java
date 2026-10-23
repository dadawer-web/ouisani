package com.ouisani.aios.core.controlplane.domain.message;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Immutable, versioned, run-scoped Agent-to-Agent message envelope. */
public record AgentMessageEnvelope(SchemaVersion schemaVersion,
                                   StableId messageId,
                                   StableId organizationId,
                                   StableId runId,
                                   StableId planVersionId,
                                   StableId fromAgentInstanceId,
                                   StableId toRole,
                                   StableId toAgentInstanceId,
                                   AgentMessageType messageType,
                                   StableId causationId,
                                   StableId correlationId,
                                   long sequence,
                                   Instant createdAt,
                                   String payloadType,
                                   AgentMessagePayload payload,
                                   List<StableId> artifactRefs,
                                   List<StableId> memoryRefs,
                                   StableId delegationId) {

    public AgentMessageEnvelope {
        schemaVersion = Objects.requireNonNull(schemaVersion, "message schema version must not be null");
        // The v1 codec and migration are exact for now.  Do not accept a
        // future minor version here and fail later with a SQLite CHECK error;
        // a new minor schema must first ship an explicit decoder/migration.
        if (!schemaVersion.equals(SchemaVersion.V1_0)) {
            throw new IllegalArgumentException("unsupported AgentMessageEnvelope schema version");
        }
        messageId = Objects.requireNonNull(messageId, "message id must not be null");
        organizationId = Objects.requireNonNull(organizationId, "message organization id must not be null");
        runId = Objects.requireNonNull(runId, "message run id must not be null");
        planVersionId = Objects.requireNonNull(planVersionId, "message plan version id must not be null");
        fromAgentInstanceId = Objects.requireNonNull(fromAgentInstanceId,
                "message source agent instance must not be null");
        if ((toRole == null) == (toAgentInstanceId == null)) {
            throw new IllegalArgumentException("message must target exactly one role or AgentInstance");
        }
        messageType = Objects.requireNonNull(messageType, "message type must not be null");
        correlationId = Objects.requireNonNull(correlationId, "message correlation id must not be null");
        if (sequence < 1) throw new IllegalArgumentException("message sequence must be positive");
        createdAt = Objects.requireNonNull(createdAt, "message createdAt must not be null");
        if (createdAt.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("message createdAt must not be before epoch");
        }
        payloadType = requiredText(payloadType, "message payload type");
        payload = Objects.requireNonNull(payload, "message payload must not be null");
        if (!payloadType.equals(payload.payloadType())) {
            throw new IllegalArgumentException("message payload type does not match payload");
        }
        validatePayloadType(messageType, payload);
        artifactRefs = refs(artifactRefs, "message artifact reference");
        memoryRefs = refs(memoryRefs, "message memory reference");
        if (messageType == AgentMessageType.TASK_HANDOFF) {
            if (delegationId == null) throw new IllegalArgumentException(
                    "task handoff must carry a delegation id");
            TaskHandoffPayload handoff = (TaskHandoffPayload) payload;
            if (!handoff.expiresAt().isAfter(createdAt)) {
                throw new IllegalArgumentException("task handoff expiry must be after message creation");
            }
        }
    }

    public boolean targetsAgentInstance() {
        return toAgentInstanceId != null;
    }

    private static void validatePayloadType(AgentMessageType type, AgentMessagePayload payload) {
        boolean valid = switch (type) {
            case TASK_HANDOFF -> payload instanceof TaskHandoffPayload;
            case RESULT -> payload instanceof ResultPayload;
            case QUESTION -> payload instanceof QuestionPayload;
            case ANSWER -> payload instanceof AnswerPayload;
            case CONTROL -> payload instanceof ControlPayload;
        };
        if (!valid) throw new IllegalArgumentException(
                "payload type is incompatible with message type " + type);
    }

    private static List<StableId> refs(List<StableId> values, String field) {
        if (values == null || values.isEmpty()) return List.of();
        LinkedHashSet<StableId> unique = new LinkedHashSet<>();
        for (StableId value : values) unique.add(Objects.requireNonNull(value, field + " must not be null"));
        return List.copyOf(unique);
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 256) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
