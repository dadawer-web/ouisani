package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AnswerPayload;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.QuestionPayload;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.LegacyAgentMessageEventAdapter;
import com.ouisani.aios.core.network.EventBus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Serialization and legacy-channel compatibility tests for AgentMessageEnvelope v1. */
class AgentMessageContractTest {

    @Test
    void versionOneEnvelopeRoundTripsThroughStableDto() {
        AgentMessageEnvelope original = message("message-contract-roundtrip", 1);
        String json = AgentMessageCodec.encode(original);

        AgentMessageEnvelope decoded = AgentMessageCodec.decode(json);

        assertEquals(original, decoded);
        assertTrue(json.contains("task_handoff.v1"));
        assertFalse(json.contains("AgentMessageEnvelope"));
        assertFalse(json.contains("Throwable"));
    }

    @Test
    void everyVersionOneMessageTypeRoundTripsWithoutJavaTypeMetadata() {
        List<AgentMessageEnvelope> messages = List.of(
                message("message-contract-task", 1),
                new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId("message-contract-result"),
                        new StableId("org-contract"), new StableId("run-contract"),
                        new StableId("plan:mission-contract:v1"), new StableId("agent-contract-from"),
                        null, new StableId("agent-contract-to"), AgentMessageType.RESULT, null,
                        new StableId("correlation-result"), 2, Instant.parse("2026-03-03T00:00:00Z"),
                        ResultPayload.TYPE, new ResultPayload("SUCCEEDED", "done", List.of(), List.of()),
                        List.of(), List.of(), null),
                new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId("message-contract-question"),
                        new StableId("org-contract"), new StableId("run-contract"),
                        new StableId("plan:mission-contract:v1"), new StableId("agent-contract-from"),
                        null, new StableId("agent-contract-to"), AgentMessageType.QUESTION, null,
                        new StableId("correlation-question"), 3, Instant.parse("2026-03-03T00:00:00Z"),
                        QuestionPayload.TYPE, new QuestionPayload("need input", List.of()),
                        List.of(), List.of(), null),
                new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId("message-contract-answer"),
                        new StableId("org-contract"), new StableId("run-contract"),
                        new StableId("plan:mission-contract:v1"), new StableId("agent-contract-from"),
                        null, new StableId("agent-contract-to"), AgentMessageType.ANSWER, null,
                        new StableId("correlation-answer"), 4, Instant.parse("2026-03-03T00:00:00Z"),
                        AnswerPayload.TYPE, new AnswerPayload("provided", List.of(), List.of()),
                        List.of(), List.of(), null),
                new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId("message-contract-control"),
                        new StableId("org-contract"), new StableId("run-contract"),
                        new StableId("plan:mission-contract:v1"), new StableId("agent-contract-from"),
                        null, new StableId("agent-contract-to"), AgentMessageType.CONTROL, null,
                        new StableId("correlation-control"), 5, Instant.parse("2026-03-03T00:00:00Z"),
                        ControlPayload.TYPE, new ControlPayload("PAUSE", "operator requested"),
                        List.of(), List.of(), null));

        for (AgentMessageEnvelope candidate : messages) {
            String json = AgentMessageCodec.encode(candidate);
            assertEquals(candidate, AgentMessageCodec.decode(json));
            assertFalse(json.contains("com.ouisani"));
            assertFalse(json.contains("java."));
        }
    }

    @Test
    void incompatibleWireSchemaIsRejectedBeforeDelivery() {
        String json = AgentMessageCodec.encode(message("message-contract-schema", 1))
                .replace("\"schemaVersion\":\"1.0\"", "\"schemaVersion\":\"2.0\"");
        assertThrows(IllegalArgumentException.class, () -> AgentMessageCodec.decode(json));
        assertThrows(IllegalArgumentException.class, () -> new AgentMessageEnvelope(
                new SchemaVersion(1, 1), new StableId("message-contract-minor"),
                new StableId("org-contract"), new StableId("run-contract"),
                new StableId("plan:mission-contract:v1"), new StableId("agent-contract-from"),
                null, new StableId("agent-contract-to"), AgentMessageType.RESULT, null,
                new StableId("correlation-minor"), 1, Instant.parse("2026-03-03T00:00:00Z"),
                ResultPayload.TYPE, new ResultPayload("SUCCEEDED", "done", List.of(), List.of()),
                List.of(), List.of(), null));
    }

    @Test
    void legacyAdapterUsesStructuredChannelAndRedactsSensitiveText() {
        AgentMessageEnvelope original = message("message-contract-legacy", 1);
        String json = AgentMessageCodec.encode(original);
        LegacyAgentMessageEventAdapter adapter = new LegacyAgentMessageEventAdapter(EventBus.instance());

        assertEquals("MESSAGE_PUBLISHED", adapter.publish(original).reason());
        assertEquals(original, adapter.deserialize(json));
        assertFalse(json.contains("AIOS-SUPER-SECRET-KEY"));
        assertFalse(json.contains("token=plain-secret-value"));
        assertTrue(json.contains("[REDACTED]"));
    }

    @Test
    void legacyAdapterPublishesTheSameStableEnvelopeOnEventBus() throws Exception {
        AgentMessageEnvelope original = message("message-contract-eventbus", 1);
        EventBus bus = EventBus.instance();
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<String> payload = new AtomicReference<>();
        java.util.function.Consumer<String> handler = value -> {
            payload.set(value);
            delivered.countDown();
        };
        bus.subscribe(LegacyAgentMessageEventAdapter.CHANNEL, handler);
        try {
            assertEquals("MESSAGE_PUBLISHED",
                    new LegacyAgentMessageEventAdapter(bus).publish(original).reason());
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
            assertEquals(original, AgentMessageCodec.decode(payload.get()));
        } finally {
            bus.unsubscribe(LegacyAgentMessageEventAdapter.CHANNEL, handler);
        }
    }

    private static AgentMessageEnvelope message(String id, long sequence) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(id),
                new StableId("org-contract"), new StableId("run-contract"),
                new StableId("plan:mission-contract:v1"), new StableId("agent-contract-from"),
                null, new StableId("agent-contract-to"), AgentMessageType.TASK_HANDOFF,
                null, new StableId("correlation-contract"), sequence,
                Instant.parse("2026-03-03T00:00:00Z"), TaskHandoffPayload.TYPE,
                new TaskHandoffPayload(
                        "acceptance with AIOS-SUPER-SECRET-KEY and ?token=plain-secret-value",
                        List.of(new StableId("artifact-contract")), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(new StableId("space-contract")),
                                Set.of("path:reports")),
                        Instant.parse("2026-03-03T00:05:00Z")),
                List.of(new StableId("artifact-contract")), List.of(),
                new StableId("delegation-contract"));
    }
}
