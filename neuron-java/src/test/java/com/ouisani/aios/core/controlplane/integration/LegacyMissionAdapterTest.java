package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.mission.MissionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LegacyMissionAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void readsLegacyMissionWithoutWritingThroughTheNewService() {
        MissionManager manager = MissionManager.instance();
        manager.setStoreFileForTest(tempDir.resolve("legacy-missions.json"));
        manager.clearForTesting();
        MissionManager.Mission legacy = manager.create("legacy goal", "ready", "next",
                MissionManager.MissionStatus.PLANNED);

        LegacyMissionAdapter adapter = new LegacyMissionAdapter(manager);
        LegacyMissionAdapter.LegacyMissionView view = adapter
                .find(new StableId(legacy.missionId())).orElseThrow();
        assertEquals(legacy.missionId(), view.missionId().value());
        assertEquals("legacy goal", view.goal());
        assertEquals("PLANNED", view.status());
        assertTrue(view.runIds().isEmpty());

        manager.setStoreFileForTest(Path.of(".aios", "missions.json"));
    }
}
