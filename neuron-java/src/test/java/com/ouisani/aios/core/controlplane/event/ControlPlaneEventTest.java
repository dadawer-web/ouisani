package com.ouisani.aios.core.controlplane.event;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ControlPlaneEventTest {

    private static EventEnvelope runStarted(long sequence, StableId eventId) {
        return new EventEnvelope(SchemaVersion.V1_0, eventId,
                ControlPlaneEvent.Type.RUN_STARTED, sequence,
                Instant.parse("2026-01-01T00:00:00Z"), "trace-1",
                new EventPayload.Data("run.started", Map.of("mode", "fixed")),
                new StableId("org-1"), null, null, null,
                new StableId("space-1"), new StableId("mission-1"),
                new StableId("run-1"), null, null);
    }

    @Test
    void requiredAndOptionalAssociationMatrixIsEnforced() {
        EventEnvelope event = runStarted(1, new StableId("event-1"));
        assertEquals(new StableId("run-1"), event.runId());
        assertTrue(ControlPlaneEvent.Type.RUN_STARTED.requiredAssociations()
                .contains(ControlPlaneEvent.Association.RUN));
        assertTrue(ControlPlaneEvent.Type.RUN_STARTED.optionalAssociations()
                .contains(ControlPlaneEvent.Association.EXECUTOR));
        assertThrows(IllegalArgumentException.class, () -> new EventEnvelope(
                SchemaVersion.V1_0, new StableId("event-missing"),
                ControlPlaneEvent.Type.RUN_STARTED, 1, Instant.now(), null,
                new EventPayload.Data("run.started", Map.of()),
                null, null, null, null, new StableId("space-1"),
                new StableId("mission-1"), new StableId("run-1"), null, null));
        assertThrows(IllegalArgumentException.class, () -> new EventEnvelope(
                SchemaVersion.V1_0, new StableId("event-system-sequence"),
                ControlPlaneEvent.Type.ORGANIZATION_CREATED, 1, Instant.now(), null,
                new EventPayload.Data("organization.created", Map.of()),
                new StableId("org-1"), null, null, null, null, null, null, null, null));
        assertEquals(event, event.envelope());
    }

    @Test
    void payloadIsStableAndErrorsDoNotCarryThrowableObjects() {
        EventPayload.Error error = new EventPayload.Error(
                "CAPABILITY_MISSING", "required capability is unavailable", true,
                Map.of("capabilityId", "cap-file"));
        assertEquals("ERROR", error.kind());
        assertEquals("CAPABILITY_MISSING", error.fields().get("code"));
        assertThrows(UnsupportedOperationException.class, () -> error.details().clear());
        assertThrows(IllegalArgumentException.class,
                () -> new EventPayload.Data("bad kind ", Map.of()));
    }

    @Test
    void eventEnvelopeIsImmutableAndSortableByRunSequence() {
        EventEnvelope first = runStarted(1, new StableId("event-1"));
        EventEnvelope second = runStarted(2, new StableId("event-2"));
        assertTrue(second.sequence() > first.sequence());
        assertNotEquals(first.eventId(), second.eventId());
        assertEquals("1.0", first.schemaVersion().toString());
    }
}
