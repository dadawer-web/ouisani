package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.MissionRoutePort;
import com.ouisani.aios.core.mission.MissionManager;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only compatibility projection for the old Mission JSON store.
 *
 * <p>The old HTTP route shape is retained for experimental clients, but its
 * mutation methods are deliberately fail-closed.  A legacy mission must be
 * imported through {@link LegacyMissionCanonicalImporter}; this adapter is
 * not allowed to create a second Mission lifecycle or silently write the old
 * JSON fact source.</p>
 */
@Deprecated(forRemoval = false)
public final class LegacyMissionRouteAdapter implements MissionRoutePort {

    private final MissionManager legacy;

    public LegacyMissionRouteAdapter() {
        this(MissionManager.instance());
    }

    public LegacyMissionRouteAdapter(MissionManager legacy) {
        this.legacy = Objects.requireNonNull(legacy, "legacy mission manager must not be null");
    }

    @Override
    public List<?> list() {
        return legacy.list();
    }

    @Override
    public Optional<?> find(String missionId) {
        return legacy.get(missionId);
    }

    @Override
    public Optional<?> create(CreateRequest request) {
        return Optional.empty();
    }

    @Override
    public Optional<?> update(UpdateRequest request) {
        return Optional.empty();
    }

    @Override
    public Optional<?> attachRun(String missionId, String runId) {
        return Optional.empty();
    }

    @Override
    public Optional<?> addKnowledge(KnowledgeRequest request) {
        return Optional.empty();
    }

    @Override
    public Optional<?> addApproval(ApprovalRequest request) {
        return Optional.empty();
    }

    @Override
    public boolean resolveApproval(String requestId) {
        return false;
    }

    @Override
    public Optional<?> complete(String missionId, String completionReport) {
        return Optional.empty();
    }
}
