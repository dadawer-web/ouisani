package com.ouisani.aios.core.controlplane.event;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Pure-Java control-plane event contract; transport adapters live elsewhere. */
public interface ControlPlaneEvent {

    EventEnvelope envelope();

    /** Stable event types and their required association matrix. */
    enum Type {
        EXECUTOR_REGISTERED(Association.EXECUTOR),
        EXECUTOR_HEALTH_CHANGED(Association.EXECUTOR),
        EXECUTOR_QUARANTINED(Association.EXECUTOR),
        EXECUTOR_STATUS_CHANGED(Association.EXECUTOR),
        ORGANIZATION_CREATED(Association.ORGANIZATION),
        ORGANIZATION_UPDATED(Association.ORGANIZATION),
        MISSION_UPDATED(Association.ORGANIZATION, Association.MISSION,
                Association.RESOURCE_SPACE),
        ROLE_CREATED(Association.ORGANIZATION),
        ROLE_UPDATED(Association.ORGANIZATION),
        AGENT_PROFILE_CREATED(Association.ORGANIZATION, Association.AGENT_PROFILE),
        AGENT_PROFILE_UPDATED(Association.ORGANIZATION, Association.AGENT_PROFILE),
        ASSIGNMENT_CREATED(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.EXECUTOR),
        ASSIGNMENT_UPDATED(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.EXECUTOR),
        ORGANIZATION_VERSION_DRAFT_CREATED(Association.ORGANIZATION),
        ORGANIZATION_VERSION_UPDATED(Association.ORGANIZATION),
        ORGANIZATION_VERSION_PUBLISHED(Association.ORGANIZATION),
        ORGANIZATION_VERSION_RETIRED(Association.ORGANIZATION),
        POLICY_VERSION_DRAFT_CREATED(Association.ORGANIZATION, Association.POLICY_SET),
        POLICY_VERSION_UPDATED(Association.ORGANIZATION, Association.POLICY_SET),
        POLICY_VERSION_PUBLISHED(Association.ORGANIZATION, Association.POLICY_SET),
        POLICY_VERSION_RETIRED(Association.ORGANIZATION, Association.POLICY_SET),
        POLICY_VERSION_BOUND(Association.ORGANIZATION, Association.POLICY_SET),
        RESOURCE_SPACE_BOUND(Association.ORGANIZATION, Association.RESOURCE_SPACE),
        MISSION_CREATED(Association.ORGANIZATION, Association.MISSION,
                Association.RESOURCE_SPACE),
        RUN_STARTED(Association.ORGANIZATION, Association.MISSION,
                Association.RESOURCE_SPACE, Association.RUN),
        RUN_PROGRESS(Association.ORGANIZATION, Association.MISSION,
                Association.RESOURCE_SPACE, Association.RUN),
        RUN_RESUME_AUTHORIZED(Association.ORGANIZATION, Association.RUN),
        RUN_RESUME_LEASE_ISSUED(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        RUN_RESUME_LEASE_CONSUMED(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        RUN_RESUME_ADAPTER_DISPATCHED(Association.ORGANIZATION, Association.AGENT_INSTANCE,
                Association.EXECUTOR, Association.RUN),
        RUN_RESUME_ADAPTER_DISPATCH_IN_DOUBT(Association.ORGANIZATION,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        RUN_RESUME_RESULT_RECORDED(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        RUN_APPROVAL_DECIDED(Association.ORGANIZATION, Association.RUN),
        RUN_CANCELLED(Association.ORGANIZATION, Association.RUN),
        RUN_COMPLETED(Association.ORGANIZATION, Association.RUN),
        ARTIFACT_RECORDED(Association.ORGANIZATION, Association.RESOURCE_SPACE,
                Association.RUN),
        AGENT_INSTANCE_STARTED(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        AGENT_INSTANCE_PROGRESS(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        AGENT_INSTANCE_RESULT(Association.ORGANIZATION, Association.AGENT_PROFILE,
                Association.AGENT_INSTANCE, Association.EXECUTOR, Association.RUN),
        AGENT_MESSAGE(Association.ORGANIZATION, Association.AGENT_INSTANCE,
                Association.RUN),
        INCIDENT_OPENED(),
        INCIDENT_UPDATED(),
        INCIDENT_ACKNOWLEDGED(),
        INCIDENT_RESOLVED(),
        ERROR();

        private final Set<Association> requiredAssociations;

        Type(Association... requiredAssociations) {
            EnumSet<Association> required = EnumSet.noneOf(Association.class);
            if (requiredAssociations != null) {
                for (Association association : requiredAssociations) {
                    required.add(Objects.requireNonNull(association, "association must not be null"));
                }
            }
            this.requiredAssociations = Set.copyOf(required);
        }

        public Set<Association> requiredAssociations() {
            return requiredAssociations;
        }

        public Set<Association> optionalAssociations() {
            EnumSet<Association> optional = EnumSet.allOf(Association.class);
            optional.removeAll(requiredAssociations);
            return Set.copyOf(optional);
        }

        public static Type fromValue(String value) {
            Objects.requireNonNull(value, "event type must not be null");
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("unknown control-plane event type", e);
            }
        }
    }

    /** IDs which may be attached to an event and participate in the matrix. */
    enum Association {
        ORGANIZATION("organizationId"),
        EXECUTOR("executorId"),
        AGENT_PROFILE("agentProfileId"),
        AGENT_INSTANCE("agentInstanceId"),
        RESOURCE_SPACE("resourceSpaceId"),
        MISSION("missionId"),
        RUN("runId"),
        NODE("nodeId"),
        POLICY_SET("policySetId");

        private final String fieldName;

        Association(String fieldName) {
            this.fieldName = fieldName;
        }

        public String fieldName() {
            return fieldName;
        }
    }
}
