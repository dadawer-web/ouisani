package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.MissionGateway;
import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.application.MissionPlanRepository;
import com.ouisani.aios.core.controlplane.domain.mission.MissionStatus;
import com.ouisani.aios.core.mission.MissionManager;

import java.util.Objects;

/**
 * Compatibility bridge for the existing MissionManager.
 *
 * <p>This bridge is an explicit compatibility boundary.  The
 * {@code ensureForRun} command requires a mounted canonical
 * {@link MissionApplicationService} and persists Mission, PlanVersion and Run
 * there.  Both observation and acceptance are also written through the
 * canonical Run journal; the deprecated MissionManager constructor is kept
 * only for source compatibility and is fail-closed for every command.</p>
 */
public final class LegacyMissionGateway implements MissionGateway {

    private final MissionApplicationService canonicalMissions;

    public LegacyMissionGateway() {
        this(MissionManager.instance());
    }

    /** Canonical composition constructor.  No legacy JSON writes are mounted. */
    public LegacyMissionGateway(MissionApplicationService canonicalMissions) {
        this.canonicalMissions = Objects.requireNonNull(canonicalMissions,
                "canonical mission service must not be null");
    }

    /**
     * Deprecated compatibility constructor.  It remains source-compatible,
     * but all commands fail closed until a canonical service is mounted.
     */
    @Deprecated(forRemoval = false)
    public LegacyMissionGateway(MissionManager missions) {
        Objects.requireNonNull(missions, "mission manager must not be null");
        this.canonicalMissions = null;
    }

    @Override
    public MissionLink ensureForRun(MissionStart request) {
        Objects.requireNonNull(request, "mission start request must not be null");
        if (canonicalMissions == null) {
            throw new IllegalStateException("CANONICAL_MISSION_SERVICE_REQUIRED");
        }
        if (request.canonicalMission() == null || request.canonicalPlan() == null) {
            throw new IllegalArgumentException("CANONICAL_MISSION_CONTEXT_REQUIRED");
        }
        if (request.policyBindingId() == null) {
            throw new IllegalArgumentException("CANONICAL_POLICY_BINDING_REQUIRED");
        }

        String source = "legacy-mission-gateway/" + request.traceId();
        MissionPlanRepository.VersionedMission mission = canonicalMissions
                .findMission(request.canonicalMission().missionId()).orElse(null);
        if (mission == null) {
            MissionApplicationService.ServiceResult<MissionPlanRepository.VersionedMission> created =
                    canonicalMissions.createMission(request.canonicalMission(), source);
            requireAccepted(created, "CANONICAL_MISSION_CREATE_REJECTED");
            mission = created.value();
        } else if (!mission.value().equals(request.canonicalMission())) {
            throw new IllegalStateException("CANONICAL_MISSION_CONFLICT");
        }

        var storedPlan = canonicalMissions.findPlan(request.canonicalMission().missionId(),
                request.canonicalPlan().version()).orElse(null);
        if (storedPlan == null) {
            MissionApplicationService.ServiceResult<MissionPlanRepository.VersionedMission> published =
                    canonicalMissions.publishPlan(request.canonicalPlan(), source);
            requireAccepted(published, "CANONICAL_PLAN_PUBLISH_REJECTED");
            mission = published.value();
        } else if (!storedPlan.equals(request.canonicalPlan())) {
            throw new IllegalStateException("CANONICAL_PLAN_CONFLICT");
        }

        if (mission.status() == MissionStatus.COMPLETED) {
            throw new IllegalStateException("CANONICAL_MISSION_TERMINAL");
        }
        if (mission.status() != MissionStatus.CONFIRMED
                || !Long.valueOf(request.canonicalPlan().version()).equals(mission.confirmedPlanVersion())) {
            MissionApplicationService.ServiceResult<MissionPlanRepository.VersionedMission> confirmed =
                    canonicalMissions.confirmPlan(request.canonicalMission().missionId(),
                            request.canonicalPlan().version(), source);
            requireAccepted(confirmed, "CANONICAL_PLAN_CONFIRM_REJECTED");
        }

        MissionApplicationService.ServiceResult<?> started = canonicalMissions.startRun(
                new MissionApplicationService.StartRunRequest(
                        request.canonicalMission().missionId(),
                        request.canonicalPlan().version(),
                        "legacy-mission-gateway/" + request.runId().value(),
                        request.policyBindingId(), request.boundBy()), request.runId());
        requireAccepted(started, "CANONICAL_RUN_START_REJECTED");
        return new MissionLink(request.canonicalMission().missionId());
    }

    @Override
    public void observeRun(RunObservation observation) {
        Objects.requireNonNull(observation, "mission observation must not be null");
        requireCanonical("CANONICAL_MISSION_SERVICE_REQUIRED");
        requireAccepted(canonicalMissions.observeRun(observation),
                "CANONICAL_MISSION_OBSERVATION_REJECTED");
    }

    @Override
    public void accept(RunAcceptance acceptance) {
        Objects.requireNonNull(acceptance, "mission acceptance must not be null");
        requireCanonical("CANONICAL_MISSION_SERVICE_REQUIRED");
        requireAccepted(canonicalMissions.acceptRun(acceptance),
                "CANONICAL_MISSION_ACCEPTANCE_REJECTED");
    }

    private void requireCanonical(String code) {
        if (canonicalMissions == null) throw new IllegalStateException(code);
    }

    private static void requireAccepted(MissionApplicationService.ServiceResult<?> result,
                                        String fallbackCode) {
        if (result != null && result.accepted()) return;
        String code = result == null || result.error() == null
                ? fallbackCode : result.error().code();
        throw new IllegalStateException(code);
    }
}
