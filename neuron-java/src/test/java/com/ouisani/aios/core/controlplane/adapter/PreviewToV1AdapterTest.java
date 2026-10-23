package com.ouisani.aios.core.controlplane.adapter;

import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Compatibility and cross-language fixture tests for the Preview-to-v1 facade. */
class PreviewToV1AdapterTest {

    private static final Instant NOW = Instant.parse("2026-08-29T08:00:00Z");

    @Test
    void describeCarriesStructuredDeprecationAndDoesNotClaimVerification() {
        PreviewToV1Adapter adapter = new PreviewToV1Adapter(new FakeAgentAdapter(false));

        PreviewToV1Adapter.V1Message<PreviewToV1Adapter.DescriptionPayload> response =
                adapter.describe("request-describe");

        assertEquals("1.0", response.schemaVersion());
        assertEquals("describe.response", response.messageType());
        assertEquals("PREVIEW_PROTOCOL_DEPRECATED", response.deprecation().code());
        assertEquals(GovernanceLevel.MANAGED, response.payload().governance().declaredLevel());
        assertEquals(PreviewToV1Adapter.VerificationStatus.UNVERIFIED,
                response.payload().governance().verificationStatus());
        assertEquals(PreviewToV1Adapter.VerificationMethod.NONE,
                response.payload().governance().verificationMethod());
        assertFalse(response.payload().flags().contains("CHECKPOINT"));
    }

    @Test
    void lifecycleMapsEventsActionAndResultWithoutChangingPreviewBehavior() {
        FakeAgentAdapter preview = new FakeAgentAdapter();
        PreviewToV1Adapter adapter = new PreviewToV1Adapter(preview);
        AgentAdapter.StartRequest request = request("start-a", "run-a", NOW,
                NOW.plusSeconds(3600));

        PreviewToV1Adapter.V1Message<PreviewToV1Adapter.StartPayload> started =
                adapter.start("request-start", request);
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED.name(), started.payload().status());
        assertEquals("run-a", started.payload().runId());
        assertEquals(started, adapter.start("request-start", request),
                "Preview repeat must preserve the original v1 response");

        PreviewToV1Adapter.EventPage firstPage = adapter.events("request-events", "org-alpha",
                "fake-executor", "run-a", AgentAdapter.EventCursor.initial()).payload();
        assertEquals(2, firstPage.events().size());
        assertEquals(2, firstPage.nextCursor().sequence());
        assertEquals("RUNNING", firstPage.events().get(1).state());
        assertTrue(adapter.events("request-events-reconnect", "org-alpha", "fake-executor",
                "run-a", firstPage.nextCursor().toPreview()).payload().events().isEmpty(),
                "a cursor reconnect must not replay already delivered events");

        preview.emitAction(new StableId("run-a"), new AgentAdapter.ActionRequest(
                new StableId("action-a"), new StableId("action-key-a"),
                FakeAgentAdapter.CAPABILITY_ID, "read", "sha256:action-a",
                Map.of("path", "summary-only", "token", "Bearer secret-value")));
        PreviewToV1Adapter.EventPage actionPage = adapter.events("request-events-2", "org-alpha",
                "fake-executor", "run-a", firstPage.nextCursor().toPreview()).payload();
        assertEquals(1, actionPage.events().size());
        assertNotNull(actionPage.events().get(0).actionRequest());
        assertFalse(actionPage.toString().contains("secret-value"));

        preview.completeSuccessfully(new StableId("run-a"));
        PreviewToV1Adapter.ResultPayload result = adapter.result("request-result", "org-alpha",
                "fake-executor", "run-a").payload();
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED.name(), result.status());
        assertEquals("succeeded", result.summary());
    }

    @Test
    void cancelAndUnsupportedCheckpointRemainStructuredAndScoped() {
        FakeAgentAdapter preview = new FakeAgentAdapter(false);
        PreviewToV1Adapter adapter = new PreviewToV1Adapter(preview);
        AgentAdapter.StartRequest request = request("start-c", "run-c", NOW,
                NOW.plusSeconds(3600));
        adapter.start("request-start-c", request);

        PreviewToV1Adapter.V1Message<PreviewToV1Adapter.CancelPayload> cancelled = adapter.cancel(
                "request-cancel", "org-alpha", "fake-executor",
                new AgentAdapter.CancelRequest(new StableId("cancel-c"),
                        new StableId("run-c"), "user_requested", NOW));
        assertEquals(AgentAdapter.OperationStatus.CONFIRMED.name(), cancelled.payload().status());
        assertTrue(cancelled.payload().confirmed());

        PreviewToV1Adapter.V1Message<PreviewToV1Adapter.OperationPayload> checkpoint =
                adapter.checkpoint("request-checkpoint", "org-alpha", "fake-executor",
                        new AgentAdapter.CheckpointRequest(new StableId("checkpoint-key"),
                                new StableId("run-c"), new StableId("checkpoint-c"), NOW));
        assertFalse(checkpoint.payload().capabilitySupported());
        assertEquals("UNSUPPORTED_CAPABILITY", checkpoint.payload().error().code());

        PreviewToV1Adapter.V1Message<PreviewToV1Adapter.CancelPayload> wrongExecutor = adapter.cancel(
                "request-wrong", "org-alpha", "another-executor",
                new AgentAdapter.CancelRequest(new StableId("cancel-wrong"),
                        new StableId("run-c"), "user_requested", NOW));
        assertFalse(wrongExecutor.payload().confirmed());
        assertEquals("ADAPTER_OPERATION_FAILED", wrongExecutor.payload().error().code());
    }

    @Test
    void generatedTypeScriptAndPythonFixturesMatchTheJavaGoldenMessages() throws Exception {
        List<String> names = List.of("describe-response.json", "start-request.json",
                "events-response.json", "cancel-request.json",
                "unsupported-checkpoint-response.json", "result-response.json");
        for (String name : names) {
            String javaJson = resource("/contracts/agent-adapter/v1/golden/" + name);
            String typescript = Files.readString(Path.of("..", "docs", "contracts", "fixtures",
                    "typescript", "agent-adapter-v1", name), StandardCharsets.UTF_8);
            String python = Files.readString(Path.of("..", "docs", "contracts", "fixtures",
                    "python", "agent-adapter-v1", name), StandardCharsets.UTF_8);
            assertEquals(JsonParser.parseString(javaJson), JsonParser.parseString(typescript), name);
            assertEquals(JsonParser.parseString(javaJson), JsonParser.parseString(python), name);
        }
    }

    private static AgentAdapter.StartRequest request(String key, String runId,
                                                     Instant requestedAt, Instant expiresAt) {
        StableId run = new StableId(runId);
        StableId organization = new StableId("org-alpha");
        StableId profile = new StableId("profile-alpha");
        StableId role = new StableId("role-alpha");
        StableId assignmentId = new StableId("assignment-" + runId);
        Instant issuedAt = requestedAt.minusSeconds(60);
        ExecutorAssignment assignment = new ExecutorAssignment(assignmentId, organization, profile,
                FakeAgentAdapter.EXECUTOR_ID, 1, issuedAt, requestedAt.plusSeconds(7200));
        AssignmentLease lease = new AssignmentLease(new StableId("lease-" + runId), assignmentId,
                run, issuedAt, expiresAt, null);
        AgentInstanceRef instance = new AgentInstanceRef(new StableId("instance-" + runId), run,
                profile, role, FakeAgentAdapter.EXECUTOR_ID);
        AgentAdapter.ResourceScope scope = new AgentAdapter.ResourceScope(
                new ResourceSpaceRef("space-" + runId), new PolicySetRef("policy-alpha", 1),
                Set.of("agent.run"));
        return new AgentAdapter.StartRequest(new StableId(key), run, assignment, lease, instance,
                new AgentAdapter.Budget(30_000, 10, 1_000_000), scope,
                Map.of("goal", "deterministic-test"), requestedAt);
    }

    private static String resource(String name) throws Exception {
        try (var stream = PreviewToV1AdapterTest.class.getResourceAsStream(name)) {
            assertNotNull(stream, name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
