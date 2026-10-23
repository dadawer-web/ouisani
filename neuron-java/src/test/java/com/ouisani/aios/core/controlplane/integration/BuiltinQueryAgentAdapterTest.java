package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.tool.QueryEngine;
import com.ouisani.aios.core.tool.QueryEngineEventListener;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import com.ouisani.aios.core.tool.ToolSdk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BuiltinQueryAgentAdapterTest {

    private static final StableId EXECUTOR = new StableId("executor-query");
    private static final StableId ORG = new StableId("org-alpha");
    private static final StableId PROFILE = new StableId("profile-query");
    private static final StableId SPACE = new StableId("space-alpha");
    private final List<BuiltinQueryAgentAdapter> adapters = new ArrayList<>();

    @AfterEach
    void closeAdapters() {
        adapters.forEach(BuiltinQueryAgentAdapter::close);
    }

    @Test
    void lifecycleUsesFixedToolSetAndStructuredEvents() throws Exception {
        AtomicInteger factoryCalls = new AtomicInteger();
        AtomicReference<List<Tool<? extends ToolInput>>> capturedTools = new AtomicReference<>();
        BuiltinQueryAgentAdapter adapter = adapter(false, factoryCalls, capturedTools);
        AgentAdapter.StartRequest request = request("run-lifecycle", "start-lifecycle",
                Instant.parse("2026-01-01T00:00:01Z"));

        AgentAdapter.StartResult started = adapter.start(request);
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, started.status());
        AgentAdapter.AdapterResult result = awaitResult(adapter, request.runId());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED, result.status());
        assertEquals("fake-result", result.summary());
        assertEquals(1, factoryCalls.get());
        assertEquals(List.of("fake-query"), capturedTools.get().stream().map(Tool::name).toList());

        List<AgentAdapter.AdapterEvent> events = adapter.events(AgentAdapter.EventCursor.initial());
        assertTrue(events.size() >= 6);
        assertEquals(AgentAdapter.AdapterRunState.STARTING, events.getFirst().state());
        assertEquals("agent.started", events.getFirst().envelope().payload().kind());
        assertTrue(events.stream().anyMatch(event ->
                "agent.action_requested".equals(event.envelope().payload().kind())));
        AgentAdapter.AdapterEvent action = events.stream()
                .filter(event -> event.actionRequest() != null).findFirst().orElseThrow();
        assertEquals(new StableId("cap-fake-query"), action.actionRequest().capabilityId());
        assertEquals("sha256:fake", action.actionRequest().actionDigest());
        assertTrue(events.stream().anyMatch(event ->
                "agent.result".equals(event.envelope().payload().kind())));

        Set<StableId> eventIds = new HashSet<>();
        long previousEnvelopeSequence = 0;
        for (AgentAdapter.AdapterEvent event : events) {
            assertEquals(request.runId(), event.envelope().runId());
            assertTrue(event.envelope().sequence() > previousEnvelopeSequence);
            previousEnvelopeSequence = event.envelope().sequence();
            assertTrue(eventIds.add(event.envelope().eventId()));
        }
        assertEquals(AgentAdapter.OperationStatus.ALREADY_DONE,
                adapter.start(request).status(), "same start key must not start twice");
        assertEquals(1, factoryCalls.get());
    }

    @Test
    void runScopedEventsNeverExposeAnotherRun() throws Exception {
        BuiltinQueryAgentAdapter adapter = adapter(false, new AtomicInteger(), new AtomicReference<>());
        AgentAdapter.StartRequest first = request("run-events-a", "start-events-a",
                Instant.parse("2026-01-01T00:00:01Z"));
        AgentAdapter.StartRequest second = request("run-events-b", "start-events-b",
                Instant.parse("2026-01-01T00:00:01Z"));

        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(first).status());
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(second).status());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED,
                awaitResult(adapter, first.runId()).status());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED,
                awaitResult(adapter, second.runId()).status());

        assertFalse(adapter.events(first.runId(), AgentAdapter.EventCursor.initial()).isEmpty());
        assertFalse(adapter.events(second.runId(), AgentAdapter.EventCursor.initial()).isEmpty());
        assertTrue(adapter.events(first.runId(), AgentAdapter.EventCursor.initial()).stream()
                .allMatch(event -> first.runId().equals(event.envelope().runId())));
        assertTrue(adapter.events(second.runId(), AgentAdapter.EventCursor.initial()).stream()
                .allMatch(event -> second.runId().equals(event.envelope().runId())));
    }

    @Test
    void queryErrorEventIsTerminalStructuredFailure() throws Exception {
        BuiltinQueryAgentAdapter adapter = new BuiltinQueryAgentAdapter(
                EXECUTOR, (request, tools, governed, listener, directory) ->
                        new FakeQueryEngine(request.runId(), listener, false, true),
                List.of(fakeTool()), List.of(capability()),
                new GovernedToolExecutor(ActionGate.instance()), GovernanceLevel.GOVERNED, true,
                scope -> "C:\\tmp", 2, 64, 10_000,
                Executors.newSingleThreadExecutor(), true);
        adapters.add(adapter);
        AgentAdapter.StartRequest request = request("run-error", "start-error",
                Instant.parse("2026-01-01T00:00:01Z"));

        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(request).status());
        AgentAdapter.AdapterResult result = awaitResult(adapter, request.runId());
        assertEquals(AgentAdapter.ResultStatus.FAILED, result.status());
        assertEquals("provider_error", result.error().code());
        assertTrue(adapter.events(request.runId(), AgentAdapter.EventCursor.initial()).stream()
                .anyMatch(event -> event.envelope().payload() instanceof com.ouisani.aios.core.controlplane.event.EventPayload.Error));
    }

    @Test
    void expiredLeaseIsRejectedBeforeEngineCreation() {
        AtomicInteger factoryCalls = new AtomicInteger();
        BuiltinQueryAgentAdapter adapter = adapter(false, factoryCalls, new AtomicReference<>());
        AgentAdapter.StartRequest request = request("run-expired", "start-expired",
                Instant.parse("2026-01-01T00:02:00Z"));

        AgentAdapter.StartResult result = adapter.start(request);
        assertEquals(AgentAdapter.OperationStatus.REJECTED, result.status());
        assertEquals("lease_expired", result.error().code());
        assertEquals(0, factoryCalls.get());
    }

    @Test
    void cancellationPropagatesAndIsIdempotent() throws Exception {
        AtomicInteger factoryCalls = new AtomicInteger();
        AtomicReference<FakeQueryEngine> engineRef = new AtomicReference<>();
        BuiltinQueryAgentAdapter adapter = blockingAdapter(factoryCalls, engineRef);
        AgentAdapter.StartRequest request = request("run-cancel", "start-cancel",
                Instant.parse("2026-01-01T00:00:01Z"));
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(request).status());
        assertTrue(engineRef.get().started.await(2, TimeUnit.SECONDS));

        AgentAdapter.CancelRequest cancel = new AgentAdapter.CancelRequest(
                new StableId("cancel-key"), request.runId(), "user requested", request.requestedAt());
        AgentAdapter.CancelResult accepted = adapter.cancel(cancel);
        assertEquals(AgentAdapter.OperationStatus.CONFIRMED, accepted.status(),
                "the fixture reaches its safe point within the bounded acknowledgement wait");
        assertTrue(accepted.confirmed());
        AgentAdapter.AdapterResult result = awaitResult(adapter, request.runId());
        assertEquals(AgentAdapter.ResultStatus.CANCELLED, result.status());
        assertEquals("run_cancelled", result.error().code());
        assertTrue(engineRef.get().interrupts.get() > 0);
        assertEquals(AgentAdapter.OperationStatus.ALREADY_DONE, adapter.cancel(cancel).status());
    }

    @Test
    void checkpointResumeAreExplicitlyUnsupportedAndGovernanceCannotOverclaim() {
        BuiltinQueryAgentAdapter adapter = adapter(false, new AtomicInteger(), new AtomicReference<>());
        AgentAdapter.StartRequest request = request("run-capability", "start-capability",
                Instant.parse("2026-01-01T00:00:01Z"));
        AgentAdapter.OperationResult checkpoint = adapter.checkpoint(new AgentAdapter.CheckpointRequest(
                new StableId("checkpoint-key"), request.runId(), new StableId("checkpoint-1"),
                request.requestedAt()));
        assertEquals(AgentAdapter.OperationStatus.REJECTED, checkpoint.status());
        assertEquals("checkpoint_unsupported", checkpoint.error().code());
        assertTrue(adapter.describe().flags().contains(AgentAdapter.CapabilityFlag.CANCEL));
        assertFalse(adapter.describe().flags().contains(AgentAdapter.CapabilityFlag.CHECKPOINT));
        assertEquals(GovernanceLevel.GOVERNED, adapter.describe().governanceLevel());

        assertThrows(IllegalArgumentException.class, () -> new BuiltinQueryAgentAdapter(
                EXECUTOR, simpleFactory(), List.of(fakeTool()),
                List.of(capability()), new GovernedToolExecutor(ActionGate.instance()),
                GovernanceLevel.GOVERNED, false, scope -> "C:\\tmp", 1, 8, 1_000,
                Executors.newSingleThreadExecutor(), true));
        assertThrows(IllegalArgumentException.class, () -> new BuiltinQueryAgentAdapter(
                EXECUTOR, simpleFactory(), List.of(fakeTool()),
                List.of(capability()), new GovernedToolExecutor(ActionGate.instance()),
                GovernanceLevel.RECOVERABLE, true, scope -> "C:\\tmp", 1, 8, 1_000,
                Executors.newSingleThreadExecutor(), true));
    }

    @Test
    void productionFactoryUsesFakeSdkButStillKeepsStableRunIdentity() throws Exception {
        ToolSdk fakeSdk = new ToolSdk() {
            @Override
            public String think(String agentId, String prompt) {
                return "fake-sdk-result";
            }

            @Override
            public String thinkStream(String agentId, String prompt,
                                      java.util.function.Consumer<String> onDelta) {
                onDelta.accept("fake-sdk-result");
                return "fake-sdk-result";
            }

            @Override
            public void writeFile(String agentId, String path, String data) {
                fail("Fake SDK writeFile must not be used by a read-only result");
            }
        };
        BuiltinQueryAgentAdapter adapter = new BuiltinQueryAgentAdapter(
                EXECUTOR, fakeSdk, List.of(fakeTool()), List.of(capability()),
                new GovernedToolExecutor(ActionGate.instance()), GovernanceLevel.GOVERNED,
                scope -> "C:\\tmp");
        adapters.add(adapter);
        AgentAdapter.StartRequest request = request("run-real-wrapper", "start-real-wrapper",
                Instant.parse("2026-01-01T00:00:01Z"));
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(request).status());
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED,
                awaitResult(adapter, request.runId()).status());
        assertFalse(adapter.events(AgentAdapter.EventCursor.initial()).isEmpty());
        assertTrue(adapter.events(AgentAdapter.EventCursor.initial()).stream()
                .allMatch(event -> request.runId().equals(event.envelope().runId())));
    }

    private BuiltinQueryAgentAdapter adapter(boolean blocking,
                                             AtomicInteger factoryCalls,
                                             AtomicReference<List<Tool<? extends ToolInput>>> capturedTools) {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        BuiltinQueryAgentAdapter.QueryEngineFactory factory = (request, tools, governed,
                                                               listener, directory) -> {
            factoryCalls.incrementAndGet();
            capturedTools.set(List.copyOf(tools));
            return new FakeQueryEngine(request.runId(), listener, blocking);
        };
        BuiltinQueryAgentAdapter adapter = new BuiltinQueryAgentAdapter(
                EXECUTOR, factory, List.of(fakeTool()),
                List.of(capability()), new GovernedToolExecutor(ActionGate.instance()),
                GovernanceLevel.GOVERNED, true, scope -> "C:\\tmp", 2, 64, 10_000,
                worker, true);
        adapters.add(adapter);
        return adapter;
    }

    private BuiltinQueryAgentAdapter blockingAdapter(AtomicInteger factoryCalls,
                                                     AtomicReference<FakeQueryEngine> engineRef) {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        BuiltinQueryAgentAdapter adapter = new BuiltinQueryAgentAdapter(
                EXECUTOR, (request, tools, governed, listener, directory) -> {
                    factoryCalls.incrementAndGet();
                    FakeQueryEngine engine = new FakeQueryEngine(request.runId(), listener, true);
                    engineRef.set(engine);
                    return engine;
                }, List.of(fakeTool()), List.of(capability()),
                new GovernedToolExecutor(ActionGate.instance()), GovernanceLevel.GOVERNED, true,
                scope -> "C:\\tmp", 2, 64, 10_000, worker, true);
        adapters.add(adapter);
        return adapter;
    }

    private static BuiltinQueryAgentAdapter.QueryEngineFactory simpleFactory() {
        return (request, tools, governed, listener, directory) ->
                new FakeQueryEngine(request.runId(), listener, false);
    }

    private AgentAdapter.StartRequest request(String runId, String startKey, Instant requestedAt) {
        StableId run = new StableId(runId);
        StableId assignmentId = new StableId("assignment-" + runId);
        Instant issued = Instant.parse("2026-01-01T00:00:00Z");
        ExecutorAssignment assignment = new ExecutorAssignment(assignmentId, ORG, PROFILE,
                EXECUTOR, 1, issued, issued.plusSeconds(3_600));
        AssignmentLease lease = new AssignmentLease(new StableId("lease-" + runId), assignmentId,
                run, issued, issued.plusSeconds(60), null);
        AgentInstanceRef instance = new AgentInstanceRef(new StableId("instance-" + runId),
                run, PROFILE, new StableId("role-query"), EXECUTOR);
        return new AgentAdapter.StartRequest(new StableId(startKey), run, assignment, lease,
                instance, new AgentAdapter.Budget(10_000, 10, 1_000_000),
                new AgentAdapter.ResourceScope(new ResourceSpaceRef(SPACE),
                        new PolicySetRef("policy-default", 1), Set.of("query")),
                Map.of("prompt", "run prompt"), requestedAt);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(new StableId("cap-fake-query"), "fake-query",
                SchemaVersion.V1_0, Set.of("fake-query"), GovernanceLevel.GOVERNED);
    }

    private static Tool<ToolInput> fakeTool() {
        return new Tool<>() {
            @Override public String name() { return "fake-query"; }
            @Override public String description() { return "offline fixture"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input,
                                             com.ouisani.aios.core.tool.ToolContext context) {
                return ToolOutput.ok("fake-tool");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    private static AgentAdapter.AdapterResult awaitResult(BuiltinQueryAgentAdapter adapter,
                                                           StableId runId) throws Exception {
        for (int i = 0; i < 200; i++) {
            AgentAdapter.AdapterResult result = adapter.result(runId);
            if (result.status() != AgentAdapter.ResultStatus.RUNNING) return result;
            Thread.sleep(10);
        }
        fail("adapter run did not finish in time");
        return null;
    }

    private static final class FakeQueryEngine extends QueryEngine {
        private final StableId runId;
        private final QueryEngineEventListener listener;
        private final boolean blocking;
        private final boolean emitError;
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger interrupts = new AtomicInteger();
        private volatile boolean interrupted;

        private FakeQueryEngine(StableId runId, QueryEngineEventListener listener, boolean blocking) {
            this(runId, listener, blocking, false);
        }

        private FakeQueryEngine(StableId runId, QueryEngineEventListener listener,
                                boolean blocking, boolean emitError) {
            super(null, "fake-agent", "C:\\tmp", List.of(),
                    new GovernedToolExecutor(ActionGate.instance()), listener,
                    () -> runId.value());
            this.runId = runId;
            this.listener = listener;
            this.blocking = blocking;
            this.emitError = emitError;
        }

        @Override
        public String query(String prompt) {
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.started(
                    runId.value(), prompt.length()));
            started.countDown();
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.actionRequested(
                    runId.value(), "fake-query", "sha256:fake", true));
            if (emitError) {
                listener.onEvent(QueryEngineEventListener.QueryEngineEvent.error(
                        runId.value(), "provider_error"));
                return "ignored-after-error";
            }
            if (blocking) {
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (interrupted) {
                listener.onEvent(QueryEngineEventListener.QueryEngineEvent.cancelled(runId.value()));
                return "cancelled";
            }
            listener.onEvent(QueryEngineEventListener.QueryEngineEvent.result(
                    runId.value(), "fake-query", "sha256:fake", true));
            return "fake-result";
        }

        @Override
        public void requestInterrupt() {
            interrupts.incrementAndGet();
            interrupted = true;
            release.countDown();
        }

        @Override
        public boolean isInterruptRequested() {
            return interrupted;
        }
    }
}
