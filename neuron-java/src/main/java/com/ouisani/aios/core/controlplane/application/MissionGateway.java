package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;

import java.util.Objects;

/**
 * Application port for the mission read model used by a control-plane run.
 * The control plane does not depend on the legacy MissionManager; an adapter
 * can keep the existing JSON-backed manager compatible until its repository
 * migration is scheduled.
 */
public interface MissionGateway {

    MissionLink ensureForRun(MissionStart request);

    void observeRun(RunObservation observation);

    void accept(RunAcceptance acceptance);

    record MissionStart(
            StableId runId,
            StableId organizationId,
            StableId agentProfileId,
            StableId executorId,
            String goal,
            String traceId,
            MissionSpec canonicalMission,
            PlanVersion canonicalPlan,
            StableId policyBindingId,
            String boundBy
    ) {
        public MissionStart {
            runId = Objects.requireNonNull(runId, "mission run id must not be null");
            organizationId = Objects.requireNonNull(
                    organizationId, "mission organization id must not be null");
            agentProfileId = Objects.requireNonNull(
                    agentProfileId, "mission agent profile id must not be null");
            executorId = Objects.requireNonNull(
                    executorId, "mission executor id must not be null");
            goal = requiredText(goal, "mission goal");
            traceId = requiredText(traceId, "mission trace id");
            if (canonicalMission != null && !organizationId.equals(canonicalMission.organizationId())) {
                throw new IllegalArgumentException("canonical mission organization does not match run");
            }
            if (canonicalMission != null && !goal.equals(canonicalMission.goal())) {
                throw new IllegalArgumentException("canonical mission goal does not match run");
            }
            if (canonicalPlan != null && canonicalMission != null
                    && !canonicalMission.missionId().equals(canonicalPlan.missionId())) {
                throw new IllegalArgumentException("canonical plan mission does not match run");
            }
            if (canonicalMission == null && canonicalPlan != null) {
                throw new IllegalArgumentException("canonical plan requires canonical mission");
            }
            if (canonicalMission == null && policyBindingId != null) {
                throw new IllegalArgumentException("policy binding requires canonical mission");
            }
            boundBy = boundBy == null ? "mission-gateway" : requiredText(boundBy, "run policy boundBy");
        }

        /** Source-compatible legacy constructor; canonical gateways reject it at execution time. */
        public MissionStart(StableId runId, StableId organizationId, StableId agentProfileId,
                            StableId executorId, String goal, String traceId) {
            this(runId, organizationId, agentProfileId, executorId, goal, traceId,
                    null, null, null, "mission-gateway");
        }
    }

    record MissionLink(StableId missionId) {
        public MissionLink {
            missionId = Objects.requireNonNull(missionId, "mission id must not be null");
        }
    }

    enum RunStatus {
        STARTING,
        RUNNING,
        CANCEL_REQUESTED,
        CANCELLED,
        SUCCEEDED,
        FAILED,
        REJECTED
    }

    record RunObservation(
            MissionLink mission,
            StableId runId,
            StableId executorId,
            RunStatus status,
            String summary,
            String traceId
    ) {
        public RunObservation {
            mission = Objects.requireNonNull(mission, "mission link must not be null");
            runId = Objects.requireNonNull(runId, "observed run id must not be null");
            executorId = Objects.requireNonNull(executorId, "observed executor id must not be null");
            status = Objects.requireNonNull(status, "observed run status must not be null");
            summary = summary == null ? "" : summary;
            traceId = requiredText(traceId, "observation trace id");
        }
    }

    record RunAcceptance(
            MissionLink mission,
            StableId runId,
            String summary,
            String traceId
    ) {
        public RunAcceptance {
            mission = Objects.requireNonNull(mission, "acceptance mission link must not be null");
            runId = Objects.requireNonNull(runId, "accepted run id must not be null");
            summary = requiredText(summary, "acceptance summary");
            traceId = requiredText(traceId, "acceptance trace id");
        }
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
