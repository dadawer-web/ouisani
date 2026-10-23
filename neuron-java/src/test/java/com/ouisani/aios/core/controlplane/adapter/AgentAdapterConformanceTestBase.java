package com.ouisani.aios.core.controlplane.adapter;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Shared Preview contract.  Concrete tests supply a real adapter composition;
 * they do not weaken assertions for a transport-specific implementation.
 */
public abstract class AgentAdapterConformanceTestBase {

    protected abstract Fixture fixture(boolean blocking);

    @Test
    void describeIsVersionedAndReportsHonestMaturity() {
        try (Fixture fixture = fixture(false)) {
            AgentAdapter.AdapterDescription description = fixture.adapter.describe();
            assertEquals(AgentAdapter.PREVIEW_VERSION, description.protocolVersion());
            assertNotNull(description.executorId());
            assertTrue(description.flags().contains(AgentAdapter.CapabilityFlag.EVENTS));
            assertTrue(description.flags().contains(AgentAdapter.CapabilityFlag.CANCEL));
            assertFalse(description.flags().contains(AgentAdapter.CapabilityFlag.CHECKPOINT));
            assertFalse(description.flags().contains(AgentAdapter.CapabilityFlag.RESUME));
            assertNotNull(description.governanceLevel());
            System.out.printf("[AdapterConformance] adapter=%s protocol=%s governance=%s flags=%s%n",
                    fixture.name, description.protocolVersion(), description.governanceLevel(),
                    description.flags());
        }
    }

    @Test
    void startIsIdempotentAndExpiredLeaseIsRejected() {
        try (Fixture fixture = fixture(false)) {
            AgentAdapter.StartResult started = fixture.adapter.start(fixture.request);
            assertTrue(started.accepted());
            AgentAdapter.StartResult repeated = fixture.adapter.start(fixture.request);
            assertTrue(repeated.accepted());
            assertEquals(fixture.request.runId(), repeated.runId());
            assertNotEquals(AgentAdapter.OperationStatus.CONFLICT, repeated.status());
            assertEquals(AgentAdapter.OperationStatus.REJECTED,
                    fixture.adapter.start(fixture.expiredRequest).status());
            assertEquals("lease_expired",
                    fixture.adapter.start(fixture.expiredRequest).error().code());
        }
    }

    @Test
    void eventsHaveScopedIdentityCursorOrderAndUniqueIds() throws Exception {
        try (Fixture fixture = fixture(false)) {
            assertTrue(fixture.adapter.start(fixture.request).accepted());
            List<AgentAdapter.AdapterEvent> events = awaitEvents(fixture, 2);
            assertFalse(events.isEmpty());
            Set<?> ids = new HashSet<>(events.stream()
                    .map(event -> event.envelope().eventId()).toList());
            assertEquals(events.size(), ids.size());
            long previousCursor = 0;
            long previousSequence = 0;
            AgentAdapter.AdapterEvent actionEvent = null;
            for (AgentAdapter.AdapterEvent event : events) {
                assertEquals(fixture.request.runId(), event.envelope().runId());
                assertEquals(fixture.adapter.describe().executorId(), event.envelope().executorId());
                assertTrue(event.cursor().sequence() > previousCursor);
                assertTrue(event.envelope().sequence() > previousSequence);
                previousCursor = event.cursor().sequence();
                previousSequence = event.envelope().sequence();
                if (event.actionRequest() != null) actionEvent = event;
            }
            assertNotNull(actionEvent, "the Preview contract must expose ActionRequest metadata");
            assertEquals(fixture.request.runId(), actionEvent.envelope().runId());
            assertFalse(actionEvent.actionRequest().actionDigest().isBlank());
            assertEquals(List.of(), fixture.adapter.events(fixture.request.runId(),
                    events.getLast().cursor()));
        }
    }

    @Test
    void cancelIsExplicitAndIdempotent() throws Exception {
        try (Fixture fixture = fixture(true)) {
            assertTrue(fixture.adapter.start(fixture.request).accepted());
            AgentAdapter.CancelRequest cancel = new AgentAdapter.CancelRequest(
                    fixture.cancelKey, fixture.request.runId(), "conformance_cancel",
                    fixture.request.requestedAt());
            AgentAdapter.CancelResult first = fixture.adapter.cancel(cancel);
            assertTrue(first.status() == AgentAdapter.OperationStatus.ACCEPTED
                    || first.status() == AgentAdapter.OperationStatus.CONFIRMED);
            assertEquals(AgentAdapter.OperationStatus.ALREADY_DONE,
                    fixture.adapter.cancel(cancel).status());
        }
    }

    @Test
    void resultAndArtifactReferencesAreStructured() throws Exception {
        try (Fixture fixture = fixture(false)) {
            assertTrue(fixture.adapter.start(fixture.request).accepted());
            awaitEvents(fixture, 2);
            AgentAdapter.AdapterResult result = awaitResult(fixture);
            assertEquals(AgentAdapter.ResultStatus.SUCCEEDED, result.status(),
                    "the normal conformance fixture must reach a successful terminal result");
            assertNotNull(result.artifacts());
            assertNotNull(result.evidence());
            result.artifacts().forEach(artifact -> {
                assertNotNull(artifact.artifactId());
                assertFalse(artifact.locator().isBlank());
                assertFalse(artifact.digest().isBlank());
            });
            result.evidence().forEach(evidence -> {
                assertNotNull(evidence.evidenceId());
                assertFalse(evidence.digest().isBlank());
            });
            if (fixture.requiresArtifactReference) {
                assertFalse(result.artifacts().isEmpty());
                assertFalse(result.evidence().isEmpty());
            }
        }
    }

    @Test
    void unsupportedCheckpointIsDeclaredAndSensitiveValuesStayOutOfOutput() throws Exception {
        try (Fixture fixture = fixture(false)) {
            assertEquals(AgentAdapter.OperationStatus.REJECTED,
                    fixture.adapter.checkpoint(new AgentAdapter.CheckpointRequest(
                            new com.ouisani.aios.core.controlplane.domain.common.StableId("checkpoint-key"),
                            fixture.request.runId(),
                            new com.ouisani.aios.core.controlplane.domain.common.StableId("checkpoint"),
                            fixture.request.requestedAt())).status());
            assertEquals(AgentAdapter.OperationStatus.REJECTED,
                    fixture.adapter.resume(new AgentAdapter.ResumeRequest(
                            new com.ouisani.aios.core.controlplane.domain.common.StableId("resume-key"),
                            fixture.request.runId(),
                            new com.ouisani.aios.core.controlplane.domain.common.StableId("checkpoint"),
                            fixture.request.requestedAt())).status());
            assertTrue(fixture.adapter.start(fixture.request).accepted());
            for (AgentAdapter.AdapterEvent event : awaitEvents(fixture, 2)) {
                assertFalse(event.message().contains(fixture.sensitiveValue));
                event.envelope().payload().fields().values()
                        .forEach(value -> assertFalse(value.contains(fixture.sensitiveValue)));
                if (event.actionRequest() != null) {
                    event.actionRequest().inputSummary().values()
                            .forEach(value -> assertFalse(value.contains(fixture.sensitiveValue)));
                }
            }
            AgentAdapter.AdapterResult result = awaitResult(fixture);
            assertFalse(result.summary().contains(fixture.sensitiveValue));
            if (result.error() != null) assertFalse(result.error().message().contains(fixture.sensitiveValue));
        }
    }

    private static List<AgentAdapter.AdapterEvent> awaitEvents(Fixture fixture, int minimum)
            throws InterruptedException {
        List<AgentAdapter.AdapterEvent> events = List.of();
        for (int i = 0; i < 100; i++) {
            events = fixture.adapter.events(fixture.request.runId(), AgentAdapter.EventCursor.initial());
            if (events.size() >= minimum) return events;
            Thread.sleep(10);
        }
        return events;
    }

    private static AgentAdapter.AdapterResult awaitResult(Fixture fixture) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            AgentAdapter.AdapterResult result = fixture.adapter.result(fixture.request.runId());
            if (result.status() != AgentAdapter.ResultStatus.RUNNING) return result;
            Thread.sleep(10);
        }
        fail("adapter result did not become terminal");
        return null;
    }

    protected static final class Fixture implements AutoCloseable {
        private final String name;
        private final AgentAdapter adapter;
        private final AgentAdapter.StartRequest request;
        private final AgentAdapter.StartRequest expiredRequest;
        private final com.ouisani.aios.core.controlplane.domain.common.StableId cancelKey;
        private final String sensitiveValue;
        private final boolean requiresArtifactReference;
        private final AutoCloseable closeAction;

        public Fixture(String name, AgentAdapter adapter, AgentAdapter.StartRequest request,
                       AgentAdapter.StartRequest expiredRequest,
                       String sensitiveValue, boolean requiresArtifactReference,
                       AutoCloseable closeAction) {
            this.name = name;
            this.adapter = adapter;
            this.request = request;
            this.expiredRequest = expiredRequest;
            this.cancelKey = new com.ouisani.aios.core.controlplane.domain.common.StableId(
                    "cancel-" + name.toLowerCase().replace('_', '-'));
            this.sensitiveValue = sensitiveValue;
            this.requiresArtifactReference = requiresArtifactReference;
            this.closeAction = closeAction;
        }

        @Override
        public void close() {
            try {
                if (closeAction != null) closeAction.close();
            } catch (Exception ignored) {
                // Test cleanup must not hide the assertion that failed first.
            }
        }
    }
}
