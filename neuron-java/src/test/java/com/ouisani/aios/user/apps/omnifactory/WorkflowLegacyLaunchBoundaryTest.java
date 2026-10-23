package com.ouisani.aios.user.apps.omnifactory;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fail-closed coverage for the old WorkflowManifest execution entry. */
class WorkflowLegacyLaunchBoundaryTest {

    @Test
    void legacyExecuteWorkflowIsDeniedBeforeWorkspaceCreation() {
        WorkflowEngine engine = new WorkflowEngine(null, null,
                new LegacyWorkflowEventBusPublisher(), WorkflowLaunchBoundary.deny());
        WorkflowManifest manifest = new WorkflowManifest("legacy-boundary", List.of());

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> engine.executeWorkflow(manifest, Map.of()));

        assertEquals("CANONICAL_WORKFLOW_LAUNCH_REQUIRED", failure.getMessage());
    }

    @Test
    void legacyExecuteDagIsDeniedBeforeWorkspaceCreation() {
        WorkflowEngine engine = new WorkflowEngine(null, null,
                new LegacyWorkflowEventBusPublisher(), WorkflowLaunchBoundary.deny());

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> engine.executeDag(List.of(), "legacy-dag"));

        assertEquals("CANONICAL_WORKFLOW_LAUNCH_REQUIRED", failure.getMessage());
    }

    @Test
    void requestAndDefaultDecisionAreStableAndNonSensitive() {
        WorkflowLaunchBoundary.Request request = new WorkflowLaunchBoundary.Request(
                "demo", 2, "mission-1", "a".repeat(64));
        assertEquals("demo", request.workflowName());
        assertEquals("mission-1", request.missionId());
        assertFalse(WorkflowLaunchBoundary.deny().preflight(request).allowed());
    }

    @Test
    void sourceChecksBoundaryBeforeWorkspaceAndDagMutation() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/apps/omnifactory/WorkflowEngine.java"),
                StandardCharsets.UTF_8);
        int methodStart = source.indexOf("public void executeWorkflow");
        int preflight = source.indexOf("legacyLaunchBoundary.preflight", methodStart);
        int workspace = source.indexOf("workspaceForWorkflow", methodStart);
        int dag = source.indexOf("executeDagInternal", methodStart);

        assertTrue(methodStart >= 0);
        assertTrue(preflight > methodStart);
        assertTrue(workspace > preflight);
        assertTrue(dag > preflight);

        int privateDag = source.indexOf("private void executeDag(List<WorkflowNode> nodes");
        int dagPreflight = source.indexOf("ensureLegacyDagLaunchAllowed", privateDag);
        int dagWorkspace = source.indexOf("workspaceForWorkflow", privateDag);
        assertTrue(privateDag >= 0);
        assertTrue(dagPreflight > privateDag);
        assertTrue(dagWorkspace > dagPreflight);
    }
}
