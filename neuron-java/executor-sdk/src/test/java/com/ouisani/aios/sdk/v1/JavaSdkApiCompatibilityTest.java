package com.ouisani.aios.sdk.v1;

import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;
import com.ouisani.aios.sdk.v1.spi.GovernedTool;
import com.ouisani.aios.sdk.v1.spi.ToolDescriptor;
import com.ouisani.aios.sdk.v1.spi.ToolRequest;
import com.ouisani.aios.sdk.v1.spi.ToolResult;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaSdkApiCompatibilityTest {
    @Test
    void publicObjectsUseV1WireNamesAndAreImmutable() throws IOException {
        ReferenceExecutor executor = ReferenceExecutor.text("executor-reference");
        ExecutorDescriptor descriptor = executor.describe();
        Map<String, Object> wire = descriptor.toDescribeWire(new StableId("describe-request"));

        assertEquals("1.0", wire.get("protocolVersion"));
        assertEquals("executor-reference", wire.get("executorId"));
        assertTrue(wire.containsKey("capabilities"));
        assertTrue(wire.containsKey("flags"));
        assertTrue(wire.containsKey("semantics"));
        assertTrue(wire.containsKey("governance"));
        assertTrue(((Map<?, ?>) wire.get("semantics")).keySet().containsAll(Set.of(
                "start", "events", "cancel", "checkpoint", "resume", "result", "health")));
        assertThrows(UnsupportedOperationException.class, () -> wire.put("unexpected", true));

        Assignment assignment = new Assignment(new StableId("assignment-contract"), SdkTestFixtures.ORG,
                SdkTestFixtures.PROFILE, SdkTestFixtures.ROLE, SdkTestFixtures.EXECUTOR, 2,
                SdkTestFixtures.NOW, SdkTestFixtures.NOW.plusSeconds(60));
        ExecutionLease lease = SdkTestFixtures.activeLease(SdkTestFixtures.RUN);
        AgentInstance instance = new AgentInstance(new StableId("instance-contract"), SdkTestFixtures.ORG,
                SdkTestFixtures.RUN, SdkTestFixtures.PROFILE, SdkTestFixtures.EXECUTOR);
        ResourceScope scope = new ResourceScope(new StableId("space-contract"), new StableId("policy-contract"),
                3, Set.of("read", "write"));
        ActionRequest action = new ActionRequest(new StableId("action-contract"),
                new StableId("action-key-contract"), new StableId("text.process"), "normalize",
                SdkTestFixtures.DIGEST, "file:///safe/input.txt?token=do-not-leak",
                Map.of("payload", "plain", "api_key", "secret-value"));
        RunnerContext context = new RunnerContext(new StableId("request-contract"),
                new StableId("start-key-contract"), SdkTestFixtures.ORG, SdkTestFixtures.RUN,
                SdkTestFixtures.NODE, SdkTestFixtures.PROFILE, instance, SdkTestFixtures.EXECUTOR,
                assignment, lease, new Budget(1_000, 2, 4096), scope,
                Map.of("text", "hello"), SdkTestFixtures.NOW, SdkTestFixtures.TRACE);
        AgentEvent event = new AgentEvent(SchemaVersion.V1_0, new StableId("event-contract"), 1,
                SdkTestFixtures.NOW, SdkTestFixtures.TRACE, SdkTestFixtures.ORG, SdkTestFixtures.EXECUTOR,
                SdkTestFixtures.PROFILE, instance.agentInstanceId(), scope.resourceSpaceId(), null,
                SdkTestFixtures.RUN, SdkTestFixtures.NODE, null, null, null, null, RunState.RUNNING,
                AgentEvent.EventKind.ACTION_REQUEST, "requested", action, null, null);
        Checkpoint checkpoint = new Checkpoint(new StableId("checkpoint-contract"), SdkTestFixtures.RUN,
                new StableId("plan-contract"), new StableId("organization-version-contract"),
                Map.of(SdkTestFixtures.NODE, "RUNNING"), List.of(new StableId("artifact-contract")),
                List.of(), 1, List.of(action.actionId()), SdkTestFixtures.NOW, SchemaVersion.V1_0,
                SdkTestFixtures.DIGEST);
        ResumeContext resume = new ResumeContext(new StableId("resume-request"),
                new StableId("resume-key"), SdkTestFixtures.ORG, SdkTestFixtures.RUN,
                SdkTestFixtures.EXECUTOR, instance.agentInstanceId(), lease, checkpoint, scope,
                SdkTestFixtures.NOW, SdkTestFixtures.TRACE);
        Cancellation cancellation = new Cancellation(new StableId("cancel-contract"),
                new StableId("cancel-key-contract"), SdkTestFixtures.ORG, SdkTestFixtures.EXECUTOR,
                SdkTestFixtures.RUN, "cancel", SdkTestFixtures.NOW, SdkTestFixtures.TRACE);

        assertEquals("agent.adapter.event", event.toWire().get("type"));
        assertEquals("ACTION_REQUEST", ((Map<?, ?>) event.toWire().get("payload")).get("kind"));
        assertEquals("[REDACTED]", action.inputSummary().get("api_key"));
        assertTrue(action.target().contains("token=[REDACTED]"));
        assertEquals("run-test", resume.runId().value());
        assertEquals("cancel-contract", cancellation.toWire().get("requestId"));
        assertThrows(UnsupportedOperationException.class, () -> context.inputs().put("x", "y"));
        assertNotNull(checkpoint.toWire().get("checksum"));

        CanonicalGovernanceContext governance = new CanonicalGovernanceContext(
                new StableId("action-test"), "sha256:" + "a".repeat(64),
                new StableId("delegation-test"), new StableId("policy-decision-test"),
                new StableId("approval-test"));
        RunnerContext governedContext = new RunnerContext(context.requestId(), context.idempotencyKey(),
                context.organizationId(), context.runId(), context.nodeId(), context.agentProfileId(),
                context.agentInstance(), context.executorId(), context.assignment(), context.lease(),
                context.budget(), context.resourceScope(), context.inputs(), context.requestedAt(),
                context.traceId(), governance);
        assertEquals(governance.toWire(), governedContext.toStartWire().get("governanceContext"));
        assertEquals("sha256:035ca80ed6d9c3e9119e74f27f4bfee4703fa0d1054051f2e16a306b04784a6a",
                governance.digest());
    }

    @Test
    void governanceDeclarationRequiresVerifiableEvidence() {
        assertThrows(IllegalArgumentException.class, () -> new GovernanceDeclaration(
                GovernanceLevel.GOVERNED,
                GovernanceDeclaration.VerificationStatus.VERIFIED,
                GovernanceDeclaration.VerificationMethod.NEURON_CONFORMANCE_V1,
                Set.of(GovernanceDeclaration.EvidenceCode.ACTION_GATE), List.of()));

        GovernanceDeclaration declaration = GovernanceDeclaration.unverified(GovernanceLevel.MANAGED,
                Set.of(GovernanceDeclaration.EvidenceCode.LEASE_ENFORCED));
        assertEquals("UNVERIFIED", declaration.toWire().get("verificationStatus"));
        assertEquals("NONE", declaration.toWire().get("verificationMethod"));
    }

    @Test
    void stableIdsRejectInternalPathSyntaxOutsideTheV1Schema() {
        assertThrows(IllegalArgumentException.class, () -> new StableId("internal/path"));
        assertThrows(IllegalArgumentException.class, () -> new StableId(" "));
        assertEquals("stable-id", new StableId("stable-id").value());
    }

    @Test
    void schemaResourceContainsTheSameV1PublicVocabulary() throws IOException {
        try (InputStream stream = getClass().getResourceAsStream(
                "/contracts/agent-adapter/v1/agent-adapter-v1.schema.json")) {
            assertNotNull(stream);
            String schema = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(schema.contains("\"schemaVersion\""));
            assertTrue(schema.contains("\"agent.adapter.event\""));
            assertTrue(schema.contains("\"checkpoint\""));
            assertTrue(schema.contains("\"resume\""));
            assertTrue(schema.contains("\"idempotencyKey\""));
            assertTrue(schema.contains("\"governance\""));
            assertTrue(schema.contains("\"canonicalGovernanceContext\""));
        }
    }

    @Test
    void toolSpiCarriesOnlyAHostGovernedRequestAndStructuredResult() {
        CapabilityDescriptor capability = new CapabilityDescriptor(new StableId("tool.capability"),
                SchemaVersion.V1_0, Set.of("read"), null, null);
        ToolDescriptor descriptor = new ToolDescriptor(new StableId("tool-reference"), capability);
        RunnerContext context = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(SdkTestFixtures.RUN), Map.of("text", "safe"));
        ActionRequest action = new ActionRequest(new StableId("tool-action"),
                new StableId("tool-action-key"), capability.capabilityId(), "read",
                SdkTestFixtures.DIGEST, "memory://safe", Map.of());
        GovernedTool tool = new GovernedTool() {
            @Override
            public ToolDescriptor describe() {
                return descriptor;
            }

            @Override
            public ToolResult execute(ToolRequest request) {
                return new ToolResult(new ActionResult(request.action().actionId(),
                        ActionResult.ActionStatus.REJECTED, null, "host decides", null));
            }
        };

        ToolResult result = tool.execute(new ToolRequest(action, context));
        assertEquals("tool-reference", tool.describe().toolId().value());
        assertEquals(ActionResult.ActionStatus.REJECTED, result.actionResult().status());
    }
}
