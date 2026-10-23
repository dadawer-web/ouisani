package com.ouisani.aios.core.controlplane.event;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/** Immutable, sortable event envelope shared by control-plane publishers. */
public record EventEnvelope(
        SchemaVersion schemaVersion,
        StableId eventId,
        ControlPlaneEvent.Type type,
        long sequence,
        Instant timestamp,
        String traceId,
        EventPayload payload,
        StableId organizationId,
        StableId executorId,
        StableId agentProfileId,
        StableId agentInstanceId,
        StableId resourceSpaceId,
        StableId missionId,
        StableId runId,
        StableId nodeId,
        StableId policySetId
) implements ControlPlaneEvent {

    public EventEnvelope {
        schemaVersion = Objects.requireNonNull(schemaVersion, "event schema version must not be null");
        eventId = Objects.requireNonNull(eventId, "event id must not be null");
        type = Objects.requireNonNull(type, "event type must not be null");
        timestamp = Objects.requireNonNull(timestamp, "event timestamp must not be null");
        payload = Objects.requireNonNull(payload, "event payload must not be null");
        traceId = normalizeOptional(traceId);
        if (sequence < 0) throw new IllegalArgumentException("event sequence must not be negative");
        if (runId == null && sequence != 0) {
            throw new IllegalArgumentException("system event sequence must be zero");
        }
        if (runId != null && sequence == 0) {
            throw new IllegalArgumentException("run event sequence must be positive");
        }
        validateRequiredAssociations(type, organizationId, executorId, agentProfileId,
                agentInstanceId, resourceSpaceId, missionId, runId, nodeId, policySetId);
    }

    @Override
    public EventEnvelope envelope() {
        return this;
    }

    public boolean isRunScoped() {
        return runId != null;
    }

    public StableId association(ControlPlaneEvent.Association association) {
        Objects.requireNonNull(association, "association must not be null");
        return switch (association) {
            case ORGANIZATION -> organizationId;
            case EXECUTOR -> executorId;
            case AGENT_PROFILE -> agentProfileId;
            case AGENT_INSTANCE -> agentInstanceId;
            case RESOURCE_SPACE -> resourceSpaceId;
            case MISSION -> missionId;
            case RUN -> runId;
            case NODE -> nodeId;
            case POLICY_SET -> policySetId;
        };
    }

    private static void validateRequiredAssociations(
            ControlPlaneEvent.Type type,
            StableId organizationId,
            StableId executorId,
            StableId agentProfileId,
            StableId agentInstanceId,
            StableId resourceSpaceId,
            StableId missionId,
            StableId runId,
            StableId nodeId,
            StableId policySetId) {
        for (ControlPlaneEvent.Association association : type.requiredAssociations()) {
            StableId value = switch (association) {
                case ORGANIZATION -> organizationId;
                case EXECUTOR -> executorId;
                case AGENT_PROFILE -> agentProfileId;
                case AGENT_INSTANCE -> agentInstanceId;
                case RESOURCE_SPACE -> resourceSpaceId;
                case MISSION -> missionId;
                case RUN -> runId;
                case NODE -> nodeId;
                case POLICY_SET -> policySetId;
            };
            if (value == null) {
                throw new IllegalArgumentException(
                        "missing required event association: " + association.fieldName());
            }
        }
    }

    private static String normalizeOptional(String value) {
        if (value == null || value.isBlank()) return null;
        if (!value.equals(value.trim())) {
            throw new IllegalArgumentException("trace id must not have padding");
        }
        return value;
    }
}
