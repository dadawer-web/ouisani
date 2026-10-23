package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.LegacyAgentMailboxProjection;
import com.ouisani.aios.core.controlplane.integration.StructuredA2aMessageIngress;
import com.ouisani.aios.core.team.AgentMailbox;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Offline proof that A2A structured ingress uses the canonical message boundary. */
class StructuredA2aMessageIngressTest {

    private static final StableId ORG = new StableId("org-a2a-ingress");
    private static final StableId RUN = new StableId("run-a2a-ingress");
    private static final StableId PLAN = new StableId("plan:a2a-ingress:v1");
    private static final StableId SOURCE = new StableId("agent-a2a-source");
    private static final StableId TARGET = new StableId("agent-a2a-target");
    private static final StableId SPACE = new StableId("space-a2a-ingress");

    @Test
    void validEnvelopeIsSentAndOnlyThenProjectedToLegacyMailbox() throws Exception {
        AgentMessageEnvelope envelope = envelope();
        AgentMailbox mailbox = new AgentMailbox(TARGET.value());
        AtomicInteger sends = new AtomicInteger();
        StructuredA2aMessageIngress ingress = ingress((message, source) -> {
            sends.incrementAndGet();
            assertEquals("a2a-ingress", source);
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, mailbox);

        StructuredA2aMessageIngress.IngestResult result = ingress.ingest(a2a(envelope));

        assertEquals(StructuredA2aMessageIngress.Status.ACCEPTED, result.status());
        assertTrue(result.legacyProjected());
        assertEquals(1, sends.get());
        MailMessage projected = mailbox.checkNext();
        assertNotNull(projected);
        assertEquals(MailMessage.MessageType.TASK_ASSIGN, projected.getType());
        assertEquals(envelope, AgentMessageCodec.decode(projected.getPayloadAsString()));
    }

    @Test
    void duplicateCanonicalMessageDoesNotDeliverToLegacyMailboxAgain() {
        AgentMailbox mailbox = new AgentMailbox(TARGET.value());
        StructuredA2aMessageIngress ingress = ingress((message, source) ->
                new AgentMessageService.SendResult(
                        AgentMessageService.Outcome.DUPLICATE, message.messageId(), "MESSAGE_DUPLICATE"),
                mailbox);

        StructuredA2aMessageIngress.IngestResult result = ingress.ingest(a2a(envelope()));

        assertEquals(StructuredA2aMessageIngress.Status.DUPLICATE, result.status());
        assertFalse(result.legacyProjected());
        assertTrue(mailbox.isEmpty());
    }

    @Test
    void malformedCanonicalPayloadIsRejectedInsteadOfFallingBackToLegacy() {
        AtomicInteger sends = new AtomicInteger();
        StructuredA2aMessageIngress ingress = ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, new AgentMailbox(TARGET.value()));
        A2aMessage malformed = new A2aMessage("a2a-malformed", A2aProtocol.MessageType.TASK_DELEGATE,
                "node-source", SOURCE.value(), "node-local", TARGET.value(),
                "{\"schemaVersion\":\"2.0\",\"messageId\":\"bad\"}", null, 10L);

        assertTrue(ingress.accepts(malformed));
        StructuredA2aMessageIngress.IngestResult result = ingress.ingest(malformed);

        assertEquals(StructuredA2aMessageIngress.Status.REJECTED, result.status());
        assertEquals("A2A_CANONICAL_ENVELOPE_INVALID", result.reasonCode());
        assertEquals(0, sends.get());
    }

    @Test
    void transportSourceMismatchIsRejectedBeforeCanonicalSend() {
        AgentMessageEnvelope envelope = envelope();
        AtomicInteger sends = new AtomicInteger();
        StructuredA2aMessageIngress ingress = ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, new AgentMailbox(TARGET.value()));
        A2aMessage forged = new A2aMessage("a2a-forged", A2aProtocol.MessageType.TASK_DELEGATE,
                "node-source", "agent-forged", "node-local", TARGET.value(),
                AgentMessageCodec.encode(envelope), null, 10L);

        StructuredA2aMessageIngress.IngestResult result = ingress.ingest(forged);

        assertEquals(StructuredA2aMessageIngress.Status.REJECTED, result.status());
        assertEquals("A2A_SOURCE_ID_MISMATCH", result.reasonCode());
        assertEquals(0, sends.get());
    }

    @Test
    void federationUsesStructuredIngressBeforeLegacyBridge() {
        AgentMessageEnvelope envelope = envelope();
        AtomicInteger sends = new AtomicInteger();
        AgentMailbox mailbox = new AgentMailbox(TARGET.value());
        StructuredA2aMessageIngress ingress = ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, mailbox);
        A2aFederation federation = A2aFederation.getInstance();
        federation.configureStructuredMessageIngress(ingress);
        try {
            federation.handleIncomingMessage(a2a(envelope));
            assertEquals(1, sends.get());
            assertNotNull(mailbox.checkNext());
        } finally {
            federation.configureStructuredMessageIngress(null);
        }
    }

    private static StructuredA2aMessageIngress ingress(
            StructuredA2aMessageIngress.CanonicalSender sender, AgentMailbox mailbox) {
        return new StructuredA2aMessageIngress(sender, new LegacyAgentMailboxProjection(),
                ignored -> mailbox);
    }

    private static A2aMessage a2a(AgentMessageEnvelope envelope) {
        return new A2aMessage("a2a-transport-" + envelope.messageId().value(),
                A2aProtocol.MessageType.TASK_DELEGATE, "node-source", SOURCE.value(),
                "node-local", TARGET.value(), AgentMessageCodec.encode(envelope), null, 10L);
    }

    private static AgentMessageEnvelope envelope() {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId("message-a2a-ingress"),
                ORG, RUN, PLAN, SOURCE, null, TARGET, AgentMessageType.TASK_HANDOFF,
                null, new StableId("correlation-a2a-ingress"), 1,
                Instant.parse("2026-08-25T00:00:00Z"), TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("acceptance", List.of(), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("path:reports")),
                        Instant.parse("2026-08-25T00:05:00Z")),
                List.of(), List.of(), new StableId("delegation-a2a-ingress"));
    }
}
