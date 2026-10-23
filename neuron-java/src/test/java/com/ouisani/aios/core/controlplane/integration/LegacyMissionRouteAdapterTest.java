package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.MissionRoutePort;
import com.ouisani.aios.core.mission.MissionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LegacyMissionRouteAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void legacyRouteIsReadOnlyAndEveryMutationFailsClosed() {
        MissionManager manager = MissionManager.instance();
        Path previous = Path.of(".aios", "missions.json");
        manager.setStoreFileForTest(tempDir.resolve("legacy-missions.json"));
        manager.clearForTesting();
        try {
            MissionManager.Mission legacy = manager.create("legacy route mission", "ready", "inspect",
                    MissionManager.MissionStatus.PLANNED);
            List<MissionManager.Mission> before = manager.list();
            LegacyMissionRouteAdapter adapter = new LegacyMissionRouteAdapter(manager);

            assertEquals(before, adapter.list());
            assertTrue(adapter.find(legacy.missionId()).isPresent());
            assertTrue(adapter.create(new MissionRoutePort.CreateRequest(
                    "must not write", "state", "next", "ACTIVE")).isEmpty());
            assertTrue(adapter.update(new MissionRoutePort.UpdateRequest(
                    legacy.missionId(), "changed", "changed", "changed", "COMPLETED",
                    0L, null, "changed")).isEmpty());
            assertTrue(adapter.attachRun(legacy.missionId(), "run-forbidden").isEmpty());
            assertTrue(adapter.addKnowledge(new MissionRoutePort.KnowledgeRequest(
                    legacy.missionId(), "note", "forbidden", "forbidden", "test")).isEmpty());
            assertTrue(adapter.addApproval(new MissionRoutePort.ApprovalRequest(
                    legacy.missionId(), "approval-forbidden", "write", "tool", "target",
                    "workflow", "trace")).isEmpty());
            assertFalse(adapter.resolveApproval("approval-forbidden"));
            assertTrue(adapter.complete(legacy.missionId(), "forbidden").isEmpty());

            assertEquals(before, manager.list(),
                    "legacy route mutations must not write the old JSON fact source");
            assertTrue(manager.get(legacy.missionId()).orElseThrow().pendingApprovals().isEmpty());
        } finally {
            manager.setStoreFileForTest(previous);
        }
    }
}
