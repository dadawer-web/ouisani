package com.ouisani.aios.core.controlplane.integration;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import com.ouisani.aios.core.workspace.ProjectWorkspaceManager;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;

import static org.junit.jupiter.api.Assertions.*;

class FileResourceConnectorArchitectureTest {

    @Test
    void connectorIsAResourceLeafAndDoesNotOwnTransportOrLegacyExecution() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "integration/FileResourceConnector.java"));
        assertFalse(source.contains("Javalin"));
        assertFalse(source.contains("HttpClient"));
        assertFalse(source.contains("ToolRegistry"));
        assertFalse(source.contains("ProcessBuilder"));
        assertFalse(source.contains("Runtime.getRuntime"));
        assertFalse(source.contains("EventBus"));
        assertTrue(source.contains("PolicyLease"));
        assertTrue(source.contains("toRealPath"));
        assertTrue(source.contains("PATH_NOT_ALLOWED"));
        assertTrue(source.contains("resourceSpace.organizationId()"));
        assertTrue(source.contains("ProjectWorkspaceManager.ProjectWorkspace"));
        assertTrue(source.contains("physicalRoot"));
        assertFalse(source.contains("VfsManager.instance()"));
    }

    @Test
    void applicationServiceIsTheOnlyLeaseIssuanceBoundary() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/controlplane/"
                + "application/ResourceSpaceApplicationService.java"));
        assertTrue(source.contains("issueLease"));
        assertTrue(source.contains("bindingId"));
        assertTrue(source.contains("runId"));
        assertTrue(source.contains("MAX_LEASE"));
        assertTrue(source.contains("POLICY_OPERATION_DENIED"));
        assertFalse(source.contains("Tool.call"));
        assertFalse(source.contains("ProcessBuilder"));
        assertFalse(source.contains("MissionManager"));
    }

    @Test
    void projectWorkspaceAdapterUsesTheExistingPhysicalRoot() throws Exception {
        Path root = Files.createTempDirectory("p1-07-project-workspace-");
        ProjectWorkspaceManager.ProjectWorkspace workspace =
                new ProjectWorkspaceManager.ProjectWorkspace(
                        "project-p1-07", "test", "/containers/project-p1-07/",
                        root.toString(), "projects/project-p1-07", 1000,
                        1L, Map.of());
        ResourceSpace resource = new ResourceSpace(new StableId("space-project-p1-07"),
                new StableId("org-p1-07"), "file", root.toString(), false, true,
                java.util.List.of(), null, "test");

        assertNotNull(FileResourceConnector.fromProjectWorkspace(resource, workspace));
        assertThrows(IllegalArgumentException.class, () ->
                FileResourceConnector.fromProjectWorkspace(resource,
                        new ProjectWorkspaceManager.ProjectWorkspace(
                                "project-other", "other", "/containers/project-other/",
                                root.resolve("other").toString(), "projects/project-other",
                                1000, 1L, Map.of())));
    }
}
