package com.ouisani.aios.user.bin;

import com.ouisani.aios.core.TaskScheduler;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fail-closed coverage for the legacy install/launch side-effect boundary. */
class AiosAppManagerLaunchBoundaryTest {

    @Test
    void legacyInstallAndRunIsDeniedBeforeWorkspaceMutation() throws Exception {
        AiosAppManager.configure(new TaskScheduler(), AppExecutionBoundary.deny(),
                (channel, payload) -> { }, AppLaunchBoundary.deny());

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> AiosAppManager.installAndRun("""
                        APP_NAME boundary_fixture
                        SPAWN worker 1
                        BUDGET 10
                        ENTRYPOINT echo safe
                        """));

        assertEquals("APP_CANONICAL_LAUNCH_REQUIRED", failure.getMessage());
    }

    @Test
    void launchRequestCopiesMountsAndBindsManifestDigest() {
        AppLaunchBoundary.LaunchRequest request = new AppLaunchBoundary.LaunchRequest(
                "demo", 2, 100, "echo safe", java.util.Map.of("/tmp/in", "/factory/in"),
                "a".repeat(64));

        assertEquals("demo", request.appName());
        assertEquals("/factory/in", request.mounts().get("/tmp/in"));
        assertEquals(64, request.manifestDigest().length());
        assertFalse(AppLaunchBoundary.deny().preflight(request).allowed());
    }

    @Test
    void sourceChecksLaunchBeforeWorkspaceAndThreadCreation() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java"),
                StandardCharsets.UTF_8);
        int methodStart = source.indexOf("public static void installAndRun");
        int preflight = source.indexOf("appLaunchBoundary.preflight", methodStart);
        int workspace = source.indexOf("workspaceForWorkflow", methodStart);
        int hostNode = source.indexOf("new HostSourceNode", methodStart);
        int spawn = source.indexOf("agent.spawn(scheduler)", methodStart);

        assertTrue(methodStart >= 0);
        assertTrue(preflight > methodStart);
        assertTrue(workspace > preflight);
        assertTrue(hostNode > preflight);
        assertTrue(spawn > preflight);
    }
}
