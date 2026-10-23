package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.ExecutorRouter;
import com.ouisani.aios.core.controlplane.application.WorkflowEnginePort;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.CanonicalRunManifest;
import com.ouisani.aios.core.controlplane.domain.mission.RunNode;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.user.apps.omnifactory.WorkflowEngine;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LegacyWorkflowEngineGatewayTest {

    @Test
    void compatibilityGatewayReceivesOnlyCanonicalManifestAndResolvedDecisions() {
        WorkflowEngine engine = mock(WorkflowEngine.class);
        LegacyWorkflowEngineGateway gateway = new LegacyWorkflowEngineGateway(engine);
        CanonicalRunManifest manifest = manifest();
        Map<StableId, ExecutorRouter.RouteDecision> decisions = decisions(manifest);

        WorkflowEnginePort.ExecutionResult result = gateway.execute(manifest, decisions);

        assertTrue(result.accepted());
        verify(engine).executeCanonical(manifest, decisions);
    }

    @Test
    void legacyEngineFailureBecomesStructuredErrorWithoutThrowableText() {
        WorkflowEngine engine = mock(WorkflowEngine.class);
        doThrow(new IllegalStateException("secret internal detail"))
                .when(engine).executeCanonical(any(CanonicalRunManifest.class), anyMap());
        LegacyWorkflowEngineGateway gateway = new LegacyWorkflowEngineGateway(engine);

        WorkflowEnginePort.ExecutionResult result = gateway.execute(manifest(), decisions(manifest()));

        assertEquals(WorkflowEnginePort.Status.REJECTED, result.status());
        assertEquals("LEGACY_WORKFLOW_REJECTED", result.code());
        assertEquals("legacy workflow compatibility execution was rejected", result.message());
    }

    private static CanonicalRunManifest manifest() {
        return new CanonicalRunManifest(new StableId("legacy-gateway-key"),
                new StableId("legacy-gateway-org"), new StableId("legacy-gateway-mission"),
                new StableId("legacy-gateway-run"), 1, new StableId("legacy-gateway-profile"),
                new StableId("legacy-gateway-space"),
                new PolicySetRef(new StableId("legacy-gateway-policy"), 1),
                new StableId("legacy-gateway-binding"), SchemaVersion.V1_0,
                Duration.ofSeconds(1), Duration.ofSeconds(2), "legacy-gateway-trace",
                "compatibility test", List.of(new RunNode(new StableId("legacy-gateway-node"),
                        new StableId("legacy-gateway-role"), "inspect", "test node", List.of(),
                        List.of())));
    }

    private static Map<StableId, ExecutorRouter.RouteDecision> decisions(CanonicalRunManifest manifest) {
        return Map.of(manifest.nodes().getFirst().nodeId(), mock(ExecutorRouter.RouteDecision.class));
    }
}
