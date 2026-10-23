package com.ouisani.aios.sdk.v1;

import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;
import com.ouisani.aios.sdk.v1.spi.AgentRunner;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceExecutorConformanceTest {
    @Test
    void startIsIdempotentAndEventsResumeByCursor() {
        ReferenceExecutor executor = ReferenceExecutor.text(SdkTestFixtures.EXECUTOR.value());
        RunnerContext context = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(SdkTestFixtures.RUN), Map.of("text", " hello "));

        AgentRunner.StartResult first = executor.start(context);
        AgentRunner.StartResult retry = executor.start(context);
        assertEquals(OperationStatus.ACCEPTED, first.status());
        assertEquals(first, retry);

        AgentRunner.EventPage beforeExecution = executor.events(new StableId("events-request-1"),
                SdkTestFixtures.ORG, SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN, EventCursor.initial());
        assertEquals(1, beforeExecution.events().size());
        assertEquals(1, beforeExecution.events().get(0).sequence());

        AgentResult result = executor.execute(SdkTestFixtures.ORG, SdkTestFixtures.RUN);
        assertEquals(RunState.SUCCEEDED, result.status());
        assertEquals(1, result.artifacts().size());
        assertEquals(1, result.evidence().size());

        AgentRunner.EventPage afterCursor = executor.events(new StableId("events-request-2"),
                SdkTestFixtures.ORG, SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN,
                beforeExecution.nextCursor());
        assertEquals(2, afterCursor.events().size());
        assertEquals(List.of(2L, 3L), afterCursor.events().stream().map(AgentEvent::sequence).toList());
        assertTrue(afterCursor.events().stream().allMatch(event -> event.toWire().containsKey("payload")));
    }

    @Test
    void duplicateStartWithDifferentSemanticInputIsRejected() {
        ReferenceExecutor executor = ReferenceExecutor.text(SdkTestFixtures.EXECUTOR.value());
        RunnerContext first = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(SdkTestFixtures.RUN), Map.of("text", "one"));
        executor.start(first);
        Assignment assignment = first.assignment();
        RunnerContext different = new RunnerContext(first.requestId(), first.idempotencyKey(), first.organizationId(),
                first.runId(), first.nodeId(), first.agentProfileId(), first.agentInstance(), first.executorId(),
                assignment, first.lease(), first.budget(), first.resourceScope(), Map.of("text", "two"),
                first.requestedAt(), first.traceId());

        AgentRunner.StartResult conflict = executor.start(different);
        assertEquals(OperationStatus.REJECTED, conflict.status());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.error().code());
    }

    @Test
    void expiredLeaseAndWrongScopeNeverStartOrExposeEvents() {
        ReferenceExecutor executor = ReferenceExecutor.text(SdkTestFixtures.EXECUTOR.value());
        ExecutionLease expired = new ExecutionLease(new StableId("lease-expired"), SdkTestFixtures.RUN,
                SdkTestFixtures.NOW.minusSeconds(300), SdkTestFixtures.NOW.minusSeconds(1),
                ExecutionLease.LeaseStatus.ACTIVE);
        RunnerContext expiredContext = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN,
                SdkTestFixtures.NOW, expired, Map.of("text", "blocked"));
        AgentRunner.StartResult rejected = executor.start(expiredContext);
        assertEquals(OperationStatus.REJECTED, rejected.status());
        assertEquals("LEASE_OR_ASSIGNMENT_INVALID", rejected.error().code());

        StableId validRunId = new StableId("run-valid-scope");
        RunnerContext validContext = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, validRunId,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(validRunId), Map.of("text", "visible"));
        assertEquals(OperationStatus.ACCEPTED, executor.start(validContext).status());

        AgentRunner.EventPage wrongExecutor = executor.events(new StableId("events-wrong-scope"),
                SdkTestFixtures.ORG, new StableId("other-executor"), validRunId, EventCursor.initial());
        assertEquals("EXECUTOR_SCOPE_MISMATCH", wrongExecutor.error().code());
        assertTrue(wrongExecutor.events().isEmpty());
    }

    @Test
    void cancellationIsConfirmedAndIdempotent() {
        ReferenceExecutor executor = ReferenceExecutor.text(SdkTestFixtures.EXECUTOR.value());
        StableId runId = new StableId("run-cancel");
        RunnerContext context = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, runId,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(runId), Map.of("text", "cancel me"));
        executor.start(context);
        Cancellation request = SdkTestFixtures.cancellation(runId, "one");

        Cancellation.Ack first = executor.cancel(request);
        Cancellation.Ack retry = executor.cancel(request);
        assertEquals(OperationStatus.CONFIRMED, first.status());
        assertTrue(first.confirmed());
        assertEquals(first, retry);
        assertEquals(RunState.CANCELLED, executor.result(SdkTestFixtures.ORG,
                SdkTestFixtures.EXECUTOR, runId).status());
    }

    @Test
    void unsupportedCheckpointAndResumeAreExplicitCapabilities() {
        ReferenceExecutor executor = ReferenceExecutor.text(SdkTestFixtures.EXECUTOR.value());
        RunnerContext context = SdkTestFixtures.context(SdkTestFixtures.EXECUTOR, SdkTestFixtures.RUN,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(SdkTestFixtures.RUN), Map.of("text", "x"));
        AgentRunner.CheckpointResult checkpoint = executor.checkpoint(context, new StableId("checkpoint-request"));
        assertFalse(checkpoint.capabilitySupported());
        assertEquals("UNSUPPORTED_CAPABILITY", checkpoint.error().code());
        Checkpoint data = new Checkpoint(new StableId("checkpoint-data"), SdkTestFixtures.RUN,
                new StableId("plan"), new StableId("org-version"), Map.of(), List.of(), List.of(), 0,
                List.of(), SdkTestFixtures.NOW, SchemaVersion.V1_0, SdkTestFixtures.DIGEST);
        ResumeContext resumeContext = new ResumeContext(new StableId("resume-request"),
                new StableId("resume-key"), SdkTestFixtures.ORG, SdkTestFixtures.RUN,
                SdkTestFixtures.EXECUTOR, context.agentInstance().agentInstanceId(), context.lease(), data,
                context.resourceScope(), SdkTestFixtures.NOW, SdkTestFixtures.TRACE);
        AgentRunner.ResumeResult resume = executor.resume(resumeContext);
        assertFalse(resume.capabilitySupported());
        assertEquals("UNSUPPORTED_CAPABILITY", resume.error().code());
        assertFalse(executor.describe().flags().contains(ExecutorDescriptor.CapabilityFlag.CHECKPOINT));
        assertFalse(executor.describe().flags().contains(ExecutorDescriptor.CapabilityFlag.RESUME));
    }

    @Test
    void actionClientIsTheOnlyActionBoundary() {
        AtomicInteger calls = new AtomicInteger();
        ReferenceExecutor executor = new ReferenceExecutor(
                ReferenceExecutor.text("executor-action").describe(),
                (action, context) -> {
                    calls.incrementAndGet();
                    return new ActionResult(action.actionId(), ActionResult.ActionStatus.COMPLETED,
                            new StableId("result-ref"), "host completed", null);
                });
        StableId runId = new StableId("run-action");
        RunnerContext context = SdkTestFixtures.context(new StableId("executor-action"), runId,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(runId), Map.of("text", "action"));
        executor.start(context);
        ActionRequest request = new ActionRequest(new StableId("action"), new StableId("action-key"),
                new StableId("text.process"), "normalize", SdkTestFixtures.DIGEST, "memory://input",
                Map.of("value", "safe"));
        ActionResult result = executor.requestAction(request, context);
        assertEquals(ActionResult.ActionStatus.COMPLETED, result.status());
        assertEquals(1, calls.get());
    }
}
