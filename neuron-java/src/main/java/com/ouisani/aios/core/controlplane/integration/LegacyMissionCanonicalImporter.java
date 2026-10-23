package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.MissionApplicationService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.MissionStatus;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * One-way importer from the legacy Mission JSON read model to the canonical
 * Mission -> PlanVersion lifecycle.
 *
 * <p>The importer requires the caller to provide the missing canonical scope
 * explicitly.  It never guesses an organization, resource, policy, plan, or
 * run from legacy display data, and it never starts WorkflowEngine.</p>
 */
public final class LegacyMissionCanonicalImporter {

    private final LegacyMissionAdapter legacy;
    private final MissionApplicationService canonical;
    private final LegacyMissionMigrationRepository markers;
    private final Clock clock;
    private final Object importLock = new Object();

    public LegacyMissionCanonicalImporter(LegacyMissionAdapter legacy,
                                          MissionApplicationService canonical,
                                          LegacyMissionMigrationRepository markers,
                                          Clock clock) {
        this.legacy = Objects.requireNonNull(legacy, "legacy mission adapter must not be null");
        this.canonical = Objects.requireNonNull(canonical,
                "canonical mission service must not be null");
        this.markers = Objects.requireNonNull(markers,
                "legacy mission marker repository must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Imports exactly one legacy mission and is safe to retry with the same request. */
    public ImportResult importOne(MigrationRequest request) {
        Objects.requireNonNull(request, "migration request must not be null");
        synchronized (importLock) {
            LegacyMissionAdapter.LegacyMissionView source = legacy
                    .find(request.legacyMissionId()).orElse(null);
            if (source == null) {
                return rejected(request.legacyMissionId(), "LEGACY_MISSION_NOT_FOUND",
                        "legacy mission is not available for import");
            }
            if (!source.goal().equals(request.canonicalMission().goal())) {
                return conflict(request.legacyMissionId(), "LEGACY_MISSION_GOAL_MISMATCH",
                        "canonical mission goal does not match the legacy source");
            }

            LegacyMissionMigrationRepository.MigrationRecord existingMarker = markers
                    .find(request.legacyMissionId()).orElse(null);
            if (existingMarker != null) {
                if (existingMarker.canonicalMissionId().equals(request.canonicalMission().missionId())
                        && existingMarker.sourceBackupRef().equals(request.sourceBackupRef())
                        && existingMarker.operator().equals(request.operator())) {
                    return idempotent(request, existingMarker);
                }
                return conflict(request.legacyMissionId(), "LEGACY_MISSION_MARKER_CONFLICT",
                        "legacy mission already has a different canonical import");
            }

            MissionApplicationService.ServiceResult<?> missionResult = ensureMission(request);
            if (!missionResult.accepted()) {
                return fromCanonicalFailure(request.legacyMissionId(), missionResult,
                        "CANONICAL_MISSION_IMPORT_REJECTED");
            }

            MissionApplicationService.ServiceResult<?> planResult = ensurePlan(request);
            if (!planResult.accepted()) {
                return fromCanonicalFailure(request.legacyMissionId(), planResult,
                        "CANONICAL_PLAN_IMPORT_REJECTED");
            }

            MissionApplicationService.ServiceResult<?> confirmationResult = ensureConfirmed(request);
            if (!confirmationResult.accepted()) {
                return fromCanonicalFailure(request.legacyMissionId(), confirmationResult,
                        "CANONICAL_PLAN_CONFIRM_REJECTED");
            }

            Instant importedAt = now();
            LegacyMissionMigrationRepository.MigrationRecord marker =
                    new LegacyMissionMigrationRepository.MigrationRecord(
                            request.legacyMissionId(), request.canonicalMission().missionId(),
                            request.sourceBackupRef(), request.operator(), importedAt);
            try {
                boolean created = markers.record(marker);
                if (!created) return idempotent(request, markers.find(request.legacyMissionId()).orElse(marker));
                return new ImportResult(Outcome.MIGRATED, request.legacyMissionId(),
                        request.canonicalMission().missionId(), "MIGRATED", 
                        "legacy mission imported into the canonical lifecycle", marker);
            } catch (LegacyMissionMigrationRepository.MigrationRepositoryException failure) {
                return rejected(request.legacyMissionId(), failure.code(),
                        failure.getMessage());
            }
        }
    }

    private MissionApplicationService.ServiceResult<?> ensureMission(MigrationRequest request) {
        MissionApplicationService.ServiceResult<?> existing = canonical
                .findMission(request.canonicalMission().missionId())
                .map(value -> new MissionApplicationService.ServiceResult<>(
                        MissionApplicationService.Outcome.IDEMPOTENT, value, null, null))
                .orElse(null);
        if (existing != null) {
            MissionApplicationService.ServiceResult<?> result = existing;
            var stored = canonical.findMission(request.canonicalMission().missionId()).orElseThrow();
            if (!stored.value().equals(request.canonicalMission())) {
                return new MissionApplicationService.ServiceResult<>(
                        MissionApplicationService.Outcome.CONFLICT, null,
                        new MissionApplicationService.ServiceError("CANONICAL_MISSION_CONFLICT",
                                "canonical mission differs from the requested import"), null);
            }
            return result;
        }
        return canonical.createMission(request.canonicalMission(), request.eventSource());
    }

    private MissionApplicationService.ServiceResult<?> ensurePlan(MigrationRequest request) {
        PlanVersion stored = canonical.findPlan(request.canonicalMission().missionId(),
                request.canonicalPlan().version()).orElse(null);
        if (stored != null) {
            if (!stored.equals(request.canonicalPlan())) {
                return new MissionApplicationService.ServiceResult<>(
                        MissionApplicationService.Outcome.CONFLICT, null,
                        new MissionApplicationService.ServiceError("CANONICAL_PLAN_CONFLICT",
                                "canonical plan differs from the requested import"), null);
            }
            return new MissionApplicationService.ServiceResult<>(
                    MissionApplicationService.Outcome.IDEMPOTENT,
                    canonical.findMission(request.canonicalMission().missionId()).orElseThrow(),
                    null, null);
        }
        return canonical.publishPlan(request.canonicalPlan(), request.eventSource());
    }

    private MissionApplicationService.ServiceResult<?> ensureConfirmed(MigrationRequest request) {
        var stored = canonical.findMission(request.canonicalMission().missionId()).orElse(null);
        if (stored == null) {
            return new MissionApplicationService.ServiceResult<>(
                    MissionApplicationService.Outcome.NOT_FOUND, null,
                    new MissionApplicationService.ServiceError("CANONICAL_MISSION_NOT_FOUND",
                            "canonical mission was not stored"), null);
        }
        if (stored.status() == MissionStatus.CONFIRMED
                && Long.valueOf(request.canonicalPlan().version()).equals(stored.confirmedPlanVersion())) {
            return new MissionApplicationService.ServiceResult<>(
                    MissionApplicationService.Outcome.IDEMPOTENT, stored, null, null);
        }
        if (stored.status() == MissionStatus.COMPLETED) {
            return new MissionApplicationService.ServiceResult<>(
                    MissionApplicationService.Outcome.CONFLICT, null,
                    new MissionApplicationService.ServiceError("CANONICAL_MISSION_TERMINAL",
                            "completed canonical mission cannot be imported"), null);
        }
        return canonical.confirmPlan(request.canonicalMission().missionId(),
                request.canonicalPlan().version(), request.eventSource());
    }

    private static ImportResult fromCanonicalFailure(StableId legacyMissionId,
                                                     MissionApplicationService.ServiceResult<?> result,
                                                     String fallbackCode) {
        String code = result.error() == null ? fallbackCode : result.error().code();
        String message = result.error() == null ? "canonical import was rejected"
                : result.error().message();
        Outcome outcome = result.outcome() == MissionApplicationService.Outcome.CONFLICT
                ? Outcome.CONFLICT : Outcome.REJECTED;
        return new ImportResult(outcome, legacyMissionId, null, code, message, null);
    }

    private static ImportResult idempotent(MigrationRequest request,
                                           LegacyMissionMigrationRepository.MigrationRecord marker) {
        return new ImportResult(Outcome.IDEMPOTENT, request.legacyMissionId(),
                request.canonicalMission().missionId(), "LEGACY_MISSION_ALREADY_MIGRATED",
                "legacy mission import is already complete", marker);
    }

    private static ImportResult rejected(StableId legacyMissionId, String code, String message) {
        return new ImportResult(Outcome.REJECTED, legacyMissionId, null, code, message, null);
    }

    private static ImportResult conflict(StableId legacyMissionId, String code, String message) {
        return new ImportResult(Outcome.CONFLICT, legacyMissionId, null, code, message, null);
    }

    private Instant now() {
        Instant value = clock.instant();
        if (value.isBefore(Instant.EPOCH)) throw new IllegalStateException("clock returned a negative timestamp");
        return value;
    }

    public enum Outcome {
        MIGRATED,
        IDEMPOTENT,
        CONFLICT,
        REJECTED
    }

    public record ImportResult(Outcome outcome, StableId legacyMissionId,
                               StableId canonicalMissionId, String code, String message,
                               LegacyMissionMigrationRepository.MigrationRecord marker) {
        public ImportResult {
            outcome = Objects.requireNonNull(outcome, "import outcome must not be null");
            legacyMissionId = Objects.requireNonNull(legacyMissionId,
                    "legacy mission id must not be null");
            code = requireText(code, "result code");
            message = requireText(message, "result message");
            if (outcome == Outcome.MIGRATED && (canonicalMissionId == null || marker == null)) {
                throw new IllegalArgumentException("migrated result must contain canonical identity and marker");
            }
        }

        public boolean accepted() {
            return outcome == Outcome.MIGRATED || outcome == Outcome.IDEMPOTENT;
        }

        private static String requireText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }
    }

    public record MigrationRequest(StableId legacyMissionId, MissionSpec canonicalMission,
                                   PlanVersion canonicalPlan, String operator,
                                   String sourceBackupRef) {
        public MigrationRequest {
            legacyMissionId = Objects.requireNonNull(legacyMissionId,
                    "legacy mission id must not be null");
            canonicalMission = Objects.requireNonNull(canonicalMission,
                    "canonical mission must not be null");
            canonicalPlan = Objects.requireNonNull(canonicalPlan,
                    "canonical plan must not be null");
            if (!legacyMissionId.equals(canonicalMission.missionId())
                    || !legacyMissionId.equals(canonicalPlan.missionId())) {
                throw new IllegalArgumentException(
                        "legacy and canonical mission identities must match");
            }
            operator = safeText(operator, "migration operator", 256);
            sourceBackupRef = safeText(sourceBackupRef, "source backup reference", 512);
        }

        String eventSource() {
            return "legacy-mission-import/" + operator;
        }

        private static String safeText(String value, String field, int maxLength) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength
                    || result.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return result;
        }
    }
}
