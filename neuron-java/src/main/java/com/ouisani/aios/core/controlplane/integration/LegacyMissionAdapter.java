package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.mission.MissionManager;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only compatibility bridge for the legacy JSON MissionManager.
 * New MissionApplicationService writes never delegate to this adapter.
 */
public final class LegacyMissionAdapter {

    private final MissionManager legacy;

    public LegacyMissionAdapter(MissionManager legacy) {
        this.legacy = Objects.requireNonNull(legacy, "legacy mission manager must not be null");
    }

    public Optional<LegacyMissionView> find(StableId missionId) {
        return legacy.get(missionId.value()).map(mission -> new LegacyMissionView(
                new StableId(mission.missionId()), mission.goal(), mission.status().name(),
                mission.runIds()));
    }

    public record LegacyMissionView(StableId missionId, String goal, String status,
                                    List<String> runIds) {
        public LegacyMissionView {
            missionId = Objects.requireNonNull(missionId, "legacy mission id must not be null");
            goal = Objects.requireNonNull(goal, "legacy mission goal must not be null");
            status = Objects.requireNonNull(status, "legacy mission status must not be null");
            runIds = runIds == null ? List.of() : List.copyOf(runIds);
        }
    }
}
