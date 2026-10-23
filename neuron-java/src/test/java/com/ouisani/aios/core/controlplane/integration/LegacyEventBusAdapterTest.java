package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.network.EventBus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LegacyEventBusAdapterTest {

    private static EventEnvelope event(long sequence, String eventId) {
        return new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId),
                ControlPlaneEvent.Type.RUN_STARTED, sequence,
                Instant.parse("2026-01-01T00:00:00Z"), "trace-1",
                new EventPayload.Data("run.started", Map.of("mode", "fixed")),
                new StableId("org-1"), null, null, null,
                new StableId("space-1"), new StableId("mission-1"),
                new StableId("run-adapter"), null, null);
    }

    private static LegacyEventBusAdapter adapter() {
        return new LegacyEventBusAdapter(EventBus.instance(),
                Map.of(ControlPlaneEvent.Type.RUN_STARTED, "test.controlplane.run_started"));
    }

    @Test
    void publishesMappedLegacyChannelAndIsIdempotentByEventId() throws Exception {
        AtomicReference<String> received = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        var handler = (java.util.function.Consumer<String>) payload -> {
            received.set(payload);
            latch.countDown();
        };
        EventBus.instance().subscribe("test.controlplane.run_started", handler);
        try {
            LegacyEventBusAdapter adapter = adapter();
            EventEnvelope event = event(1, "event-adapter-1");
            DomainEventPublisher.PublishResult published = adapter.publish(event);
            assertEquals(DomainEventPublisher.Outcome.PUBLISHED, published.outcome());
            assertTrue(latch.await(2, TimeUnit.SECONDS));
            assertNotNull(received.get());
            assertTrue(received.get().contains("\"eventId\":\"event-adapter-1\""));
            assertEquals(DomainEventPublisher.Outcome.DUPLICATE,
                    adapter.publish(event).outcome());
        } finally {
            EventBus.instance().unsubscribe("test.controlplane.run_started", handler);
        }
    }

    @Test
    void rejectsOutOfOrderSequenceAndConflictingEventId() {
        LegacyEventBusAdapter adapter = adapter();
        assertEquals(DomainEventPublisher.Outcome.PUBLISHED,
                adapter.publish(event(2, "event-sequence-1")).outcome());
        assertEquals(DomainEventPublisher.Outcome.REJECTED,
                adapter.publish(event(1, "event-sequence-2")).outcome());

        EventEnvelope sameIdDifferentPayload = new EventEnvelope(
                SchemaVersion.V1_0, new StableId("event-sequence-1"),
                ControlPlaneEvent.Type.RUN_STARTED, 3,
                Instant.parse("2026-01-01T00:00:00Z"), "trace-1",
                new EventPayload.Data("run.started", Map.of("mode", "different")),
                new StableId("org-1"), null, null, null,
                new StableId("space-1"), new StableId("mission-1"),
                new StableId("run-adapter"), null, null);
        assertEquals(DomainEventPublisher.Outcome.REJECTED,
                adapter.publish(sameIdDifferentPayload).outcome());
    }

    @Test
    void stableDtoSerializesAndRoundTripsWithoutInternalTypes() {
        LegacyEventBusAdapter adapter = adapter();
        EventEnvelope original = event(1, "event-roundtrip");
        String json = adapter.serialize(original);
        EventEnvelope restored = adapter.deserialize(json);
        assertEquals(original, restored);
        assertFalse(json.contains("Throwable"));
        assertFalse(json.contains("EventEnvelope$"));
    }

    @Test
    void structuredErrorsAndCompatibleMinorVersionsRoundTrip() {
        LegacyEventBusAdapter adapter = adapter();
        EventEnvelope original = new EventEnvelope(
                new SchemaVersion(1, 1), new StableId("event-error"),
                ControlPlaneEvent.Type.ERROR, 0,
                Instant.parse("2026-01-01T00:00:00Z"), "trace-error",
                new EventPayload.Error("CAPABILITY_MISSING", "capability is unavailable", true,
                        Map.of("capabilityId", "cap-file")),
                null, null, null, null, null, null, null, null, null);

        String json = adapter.serialize(original);
        EventEnvelope restored = adapter.deserialize(json);
        assertEquals(original, restored);
        assertTrue(restored.schemaVersion().isCompatibleWith(SchemaVersion.V1_0));
        assertTrue(json.contains("\"code\":\"CAPABILITY_MISSING\""));
        assertFalse(json.contains("Throwable"));

        String unsupportedMajor = json.replace("\"schemaVersion\":\"1.1\"",
                "\"schemaVersion\":\"2.0\"");
        assertThrows(IllegalArgumentException.class, () -> adapter.deserialize(unsupportedMajor));
    }

    @Test
    void missingLegacyMappingIsStructuredRejection() {
        LegacyEventBusAdapter adapter = new LegacyEventBusAdapter(EventBus.instance(),
                Map.of(ControlPlaneEvent.Type.ORGANIZATION_CREATED, "test.controlplane.org"));
        assertEquals(DomainEventPublisher.Outcome.REJECTED,
                adapter.publish(event(1, "event-unmapped")).outcome());
    }

    @Test
    void missingEnvelopeIsRejectedWithoutInventingAnEventId() {
        DomainEventPublisher.PublishResult result = adapter().publish(null);
        assertEquals(DomainEventPublisher.Outcome.REJECTED, result.outcome());
        assertNull(result.eventId());
        assertEquals("missing_event_envelope", result.reason());
    }
}
