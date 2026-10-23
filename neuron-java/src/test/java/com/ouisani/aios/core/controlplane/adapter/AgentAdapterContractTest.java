package com.ouisani.aios.core.controlplane.adapter;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AgentAdapterContractTest {

    private static final Instant NOW = Instant.parse("2026-08-22T12:00:00Z");

    @Test
    void describeIsVersionedAndDeclaresExplicitCapabilitiesAndGovernance() {
        AgentAdapter adapter = new FakeAgentAdapter();

        AgentAdapter.AdapterDescription description = adapter.describe();

        assertEquals(SchemaVersion.V1_0, description.protocolVersion());
        assertEquals(FakeAgentAdapter.EXECUTOR_ID, description.executorId());
        assertEquals(GovernanceLevel.MANAGED, description.governanceLevel());
        assertTrue(description.flags().contains(AgentAdapter.CapabilityFlag.CANCEL));
        assertTrue(description.flags().contains(AgentAdapter.CapabilityFlag.CHECKPOINT));
        assertTrue(description.capabilities().get(0).supportsOperation("start"));
        assertThrows(UnsupportedOperationException.class,
                () -> description.flags().clear());
    }

    @Test
    void lifecycleProducesStructuredEventsActionRequestAndResult() {
        FakeAgentAdapter adapter = new FakeAgentAdapter();
        AgentAdapter.StartResult started = adapter.start(request("start-a", "run-a", NOW,
                NOW.plusSeconds(3600)));

        assertTrue(started.accepted());
        assertEquals(AgentAdapter.AdapterRunState.RUNNING, started.state());
        List<AgentAdapter.AdapterEvent> events = adapter.events(AgentAdapter.EventCursor.initial());
        assertEquals(2, events.size());
        assertEquals(AgentAdapter.AdapterRunState.STARTING, events.get(0).state());
        assertEquals(AgentAdapter.AdapterRunState.RUNNING, events.get(1).state());
        assertEquals(FakeAgentAdapter.EXECUTOR_ID, events.get(0).envelope().executorId());
        assertEquals(new StableId("run-a"), events.get(0).envelope().runId());

        adapter.emitAction(new StableId("run-a"), new AgentAdapter.ActionRequest(
                new StableId("action-a"), new StableId("action-key-a"),
                FakeAgentAdapter.CAPABILITY_ID, "read", "sha256:action-a",
                java.util.Map.of("path", "summary-only")));
        assertNotNull(adapter.events(new AgentAdapter.EventCursor(2, "fake-event-2"))
                .get(0).actionRequest());

        adapter.completeSuccessfully(new StableId("run-a"));
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED,
                adapter.result(new StableId("run-a")).status());
    }

    @Test
    void repeatedStartIsIdempotentAndDifferentPayloadConflicts() {
        FakeAgentAdapter adapter = new FakeAgentAdapter();
        AgentAdapter.StartRequest first = request("same-key", "run-a", NOW, NOW.plusSeconds(3600));

        AgentAdapter.StartResult firstResult = adapter.start(first);
        AgentAdapter.StartResult repeated = adapter.start(first);
        AgentAdapter.StartResult conflict = adapter.start(
                request("same-key", "run-b", NOW, NOW.plusSeconds(3600)));

        assertEquals(firstResult, repeated);
        assertEquals(AgentAdapter.OperationStatus.CONFLICT, conflict.status());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.error().code());
    }

    @Test
    void cancellationPropagatesAndRepeatsSafely() {
        FakeAgentAdapter adapter = new FakeAgentAdapter();
        adapter.start(request("start-c", "run-c", NOW, NOW.plusSeconds(3600)));
        AgentAdapter.CancelRequest cancel = new AgentAdapter.CancelRequest(
                new StableId("cancel-c"), new StableId("run-c"), "user_requested", NOW);

        AgentAdapter.CancelResult first = adapter.cancel(cancel);
        AgentAdapter.CancelResult repeated = adapter.cancel(cancel);

        assertTrue(first.confirmed());
        assertEquals(AgentAdapter.OperationStatus.CONFIRMED, first.status());
        assertEquals(first, repeated);
        assertEquals(AgentAdapter.ResultStatus.CANCELLED,
                adapter.result(new StableId("run-c")).status());
    }

    @Test
    void expiredLeaseAndIllegalTransitionsAreRejected() {
        FakeAgentAdapter adapter = new FakeAgentAdapter();
        AgentAdapter.StartResult expired = adapter.start(request("expired", "run-expired", NOW,
                NOW.minusSeconds(1)));

        assertEquals(AgentAdapter.OperationStatus.REJECTED, expired.status());
        assertEquals("LEASE_EXPIRED", expired.error().code());
        assertFalse(AgentAdapter.AdapterRunState.SUCCEEDED
                .canTransitionTo(AgentAdapter.AdapterRunState.RUNNING));
        assertFalse(AgentAdapter.AdapterRunState.CANCELLED
                .canTransitionTo(AgentAdapter.AdapterRunState.SUCCEEDED));
    }

    @Test
    void unsupportedCheckpointAndResumeAreStructuredNotExceptions() {
        FakeAgentAdapter adapter = new FakeAgentAdapter(false);
        AgentAdapter.CheckpointRequest checkpoint = new AgentAdapter.CheckpointRequest(
                new StableId("checkpoint-u"), new StableId("run-u"),
                new StableId("cp-u"), NOW);
        AgentAdapter.ResumeRequest resume = new AgentAdapter.ResumeRequest(
                new StableId("resume-u"), new StableId("run-u"),
                new StableId("cp-u"), NOW);

        assertEquals("UNSUPPORTED_CAPABILITY", adapter.checkpoint(checkpoint).error().code());
        assertEquals("UNSUPPORTED_CAPABILITY", adapter.resume(resume).error().code());
        assertFalse(adapter.describe().flags().contains(AgentAdapter.CapabilityFlag.CHECKPOINT));
        assertFalse(adapter.describe().flags().contains(AgentAdapter.CapabilityFlag.RESUME));
    }

    private static AgentAdapter.StartRequest request(String key, String runId,
                                                      Instant requestedAt,
                                                      Instant leaseExpiresAt) {
        StableId run = new StableId(runId);
        StableId organization = new StableId("org-alpha");
        StableId profile = new StableId("profile-alpha");
        StableId role = new StableId("role-alpha");
        StableId assignmentId = new StableId("assignment-" + runId);
        Instant issuedAt = requestedAt.minusSeconds(60);
        ExecutorAssignment assignment = new ExecutorAssignment(assignmentId, organization, profile,
                FakeAgentAdapter.EXECUTOR_ID, 1, issuedAt, requestedAt.plusSeconds(7200));
        AssignmentLease lease = new AssignmentLease(new StableId("lease-" + runId), assignmentId,
                run, issuedAt, leaseExpiresAt, null);
        AgentInstanceRef instance = new AgentInstanceRef(new StableId("instance-" + runId), run,
                profile, role, FakeAgentAdapter.EXECUTOR_ID);
        AgentAdapter.ResourceScope scope = new AgentAdapter.ResourceScope(
                new ResourceSpaceRef("space-" + runId), new PolicySetRef("policy-alpha", 1),
                Set.of("agent.run"));
        return new AgentAdapter.StartRequest(new StableId(key), run, assignment, lease, instance,
                new AgentAdapter.Budget(30_000, 10, 1_000_000), scope,
                java.util.Map.of("goal", "deterministic-test"), requestedAt);
    }
}
