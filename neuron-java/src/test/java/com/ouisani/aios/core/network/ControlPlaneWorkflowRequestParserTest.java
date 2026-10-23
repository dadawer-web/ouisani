package com.ouisani.aios.core.network;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ControlPlaneWorkflowRequestParserTest {

    @Test
    void canonicalPayloadParsesStableScopeAndCapabilityRequirement() {
        String payload = """
                {
                  "idempotencyKey":"deploy-1",
                  "organizationId":"org-1",
                  "missionId":"mission-1",
                  "runId":"run-1",
                  "planVersion":"1",
                  "agentProfileId":"profile-1",
                  "resourceSpaceId":"space-1",
                  "policySetId":"policy-1",
                  "policyVersion":"1",
                  "policyBindingId":"binding-1",
                  "protocolVersion":"1.0",
                  "leaseDurationMillis":"1000",
                  "budgetMillis":"2000",
                  "traceId":"trace-1",
                  "goal":"offline goal",
                  "nodes":[{
                    "nodeId":"node-1",
                    "roleId":"role-1",
                    "kind":"inspect",
                    "description":"inspect workspace",
                    "resourceOperation":"read",
                    "capabilityRequirements":[{
                      "capabilityId":"cap-1",
                      "schemaVersion":"1.0",
                      "requiredOperations":["read"],
                      "minimumGovernance":"MANAGED"
                    }]
                  }]
                }
                """;

        var manifest = ControlPlaneWorkflowRequestParser.parse(payload);
        assertEquals(SchemaVersion.V1_0, manifest.protocolVersion());
        assertEquals("run-1", manifest.runId().value());
        assertEquals("role-1", manifest.nodes().getFirst().roleId().value());
        assertEquals("cap-1", manifest.nodes().getFirst().capabilityRequirements()
                .getFirst().capabilityId().value());
    }

    @Test
    void legacyWorkflowPayloadIsRejectedWithoutControlPlaneScope() {
        String legacy = "{\"workflowName\":\"old\",\"nodes\":[{"
                + "\"instanceId\":\"node-1\",\"role\":\"Worker\"}]}";
        var error = assertThrows(ControlPlaneWorkflowRequestParser.RequestException.class,
                () -> ControlPlaneWorkflowRequestParser.parse(legacy));
        assertEquals("CONTROL_PLANE_CONTEXT_REQUIRED", error.code());
    }
}
