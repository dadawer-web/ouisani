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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Offline proof that remote A2A callbacks are versioned, Run-scoped and
 * routed through StructuredA2aMessageIngress before any legacy projection.
 */
class A2aFederationRemoteIngressTest {

    private A2aFederation federation;
    private String localNode;
    private String remoteNode;

    @BeforeEach
    void setUp() {
        federation = A2aFederation.getInstance();
        localNode = "node-a2a-local-" + UUID.randomUUID();
        remoteNode = "node-a2a-remote-" + UUID.randomUUID();
        federation.setLocalNodeId(localNode);
        federation.configureStructuredMessageIngress(null);
        federation.configureLegacyA2aCompatibility(false);
    }

    @AfterEach
    void tearDown() {
        federation.configureStructuredMessageIngress(null);
        federation.configureLegacyA2aCompatibility(false);
        federation.deregisterRemoteNode(remoteNode);
    }

    @Test
    void validRemoteEnvelopeIsIngestedAndDuplicateEventIsNotProjectedTwice() {
        AgentMailbox mailbox = new AgentMailbox("agent-a2a-target");
        AtomicInteger sends = new AtomicInteger();
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        federation.configureStructuredMessageIngress(ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, mailbox));
        AgentMessageEnvelope envelope = envelope("a2a-remote-valid", "run-a2a-remote-valid");
        A2aMessage message = remoteMessage(envelope, A2aProtocol.MessageType.TASK_DELEGATE);

        A2aFederation.RemoteIngressResult first = federation.handleIncomingRemoteMessage(message);
        A2aFederation.RemoteIngressResult duplicate = federation.handleIncomingRemoteMessage(message);

        assertEquals(A2aFederation.Status.ACCEPTED, first.status());
        assertEquals(A2aFederation.Status.DUPLICATE, duplicate.status());
        assertEquals(1, sends.get());
        assertNotNull(mailbox.checkNext());
        assertNull(mailbox.checkNext());
    }

    @Test
    void missingSchemaRunOrEventAgreementIsRejectedBeforeCanonicalSend() {
        AtomicInteger sends = new AtomicInteger();
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        federation.configureStructuredMessageIngress(ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, new AgentMailbox("agent-a2a-target")));
        AgentMessageEnvelope envelope = envelope("a2a-remote-metadata", "run-a2a-remote-metadata");

        A2aFederation.RemoteIngressResult schema = federation.handleIncomingRemoteMessage(
                remoteMessage(envelope, A2aProtocol.MessageType.TASK_DELEGATE)
                        .withTransportContext("9.9", envelope.messageId().value(), envelope.runId().value()));
        A2aFederation.RemoteIngressResult run = federation.handleIncomingRemoteMessage(
                remoteMessage(envelope, A2aProtocol.MessageType.TASK_DELEGATE)
                        .withTransportContext(A2aProtocol.PROTOCOL_VERSION,
                                envelope.messageId().value(), null));
        A2aFederation.RemoteIngressResult event = federation.handleIncomingRemoteMessage(
                remoteMessage(envelope, A2aProtocol.MessageType.TASK_DELEGATE)
                        .withTransportContext(A2aProtocol.PROTOCOL_VERSION,
                                "different-event", envelope.runId().value()));

        assertEquals("A2A_SCHEMA_VERSION_UNSUPPORTED", schema.reasonCode());
        assertEquals("A2A_RUN_ID_MISSING", run.reasonCode());
        assertEquals("A2A_EVENT_ID_MISMATCH", event.reasonCode());
        assertEquals(0, sends.get());
    }

    @Test
    void unknownRemoteNodeAndForgedAgentAreRejected() {
        AgentMessageEnvelope envelope = envelope("a2a-remote-identity", "run-a2a-remote-identity");
        AtomicInteger sends = new AtomicInteger();
        federation.configureStructuredMessageIngress(ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, new AgentMailbox("agent-a2a-target")));

        A2aFederation.RemoteIngressResult unknown = federation.handleIncomingRemoteMessage(
                remoteMessage(envelope, A2aProtocol.MessageType.TASK_DELEGATE));
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        A2aMessage forged = new A2aMessage(envelope.messageId().value(),
                A2aProtocol.MessageType.TASK_DELEGATE, remoteNode, "agent-forged",
                localNode, "agent-a2a-target", AgentMessageCodec.encode(envelope), null,
                System.currentTimeMillis(), A2aProtocol.PROTOCOL_VERSION,
                envelope.messageId().value(), envelope.runId().value());
        A2aFederation.RemoteIngressResult identity = federation.handleIncomingRemoteMessage(forged);

        assertEquals("A2A_SOURCE_NODE_UNKNOWN", unknown.reasonCode());
        assertEquals("A2A_SOURCE_AGENT_MISMATCH", identity.reasonCode());
        assertEquals(0, sends.get());
    }

    @Test
    void nonStructuredRemoteTaskCannotFallBackToLegacyMailbox() {
        AgentMailbox mailbox = new AgentMailbox("agent-a2a-target");
        AtomicInteger sends = new AtomicInteger();
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        federation.configureStructuredMessageIngress(ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, mailbox));
        A2aMessage legacy = new A2aMessage("a2a-remote-legacy", A2aProtocol.MessageType.TASK_DELEGATE,
                remoteNode, "agent-a2a-source", localNode, "agent-a2a-target",
                "legacy task text", null, System.currentTimeMillis(),
                A2aProtocol.PROTOCOL_VERSION, "a2a-remote-legacy", "run-a2a-legacy");

        A2aFederation.RemoteIngressResult result = federation.handleIncomingRemoteMessage(legacy);

        assertEquals(A2aFederation.Status.REJECTED, result.status());
        assertEquals("A2A_CANONICAL_ENVELOPE_INVALID", result.reasonCode());
        assertEquals(0, sends.get());
        assertTrue(mailbox.isEmpty());
    }

    @Test
    void eventIdCannotBeReusedAcrossRuns() {
        AtomicInteger sends = new AtomicInteger();
        AgentMailbox mailbox = new AgentMailbox("agent-a2a-target");
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        federation.configureStructuredMessageIngress(ingress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, mailbox));
        AgentMessageEnvelope firstEnvelope = envelope("a2a-event-reuse", "run-a2a-first");
        AgentMessageEnvelope secondEnvelope = envelope("a2a-event-reuse", "run-a2a-second");

        assertEquals(A2aFederation.Status.ACCEPTED,
                federation.handleIncomingRemoteMessage(remoteMessage(firstEnvelope,
                        A2aProtocol.MessageType.TASK_DELEGATE)).status());
        A2aFederation.RemoteIngressResult reused = federation.handleIncomingRemoteMessage(
                remoteMessage(secondEnvelope, A2aProtocol.MessageType.TASK_DELEGATE));

        assertEquals("A2A_EVENT_ID_REUSED_ACROSS_RUN", reused.reasonCode());
        assertEquals(1, sends.get());
    }

    @Test
    void outboundUnscopedTaskFailsBeforeHttpTransport() {
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        A2aMessage unscoped = new A2aMessage("a2a-outbound-unscoped",
                A2aProtocol.MessageType.TASK_DELEGATE, localNode, "agent-a2a-source",
                remoteNode, "agent-a2a-target", "legacy task", null,
                System.currentTimeMillis());

        CompletionException failure = assertThrows(CompletionException.class,
                () -> federation.sendMessage(unscoped).join());

        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals("A2A_RUN_ID_MISSING", failure.getCause().getMessage());
    }

    @Test
    void outboundLegacyControlFailsBeforeHttpTransport() {
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        A2aMessage legacyControl = new A2aMessage(
                "a2a-outbound-legacy-control", A2aProtocol.MessageType.HEARTBEAT,
                localNode, "agent-a2a-source", remoteNode, null, "{}", null,
                System.currentTimeMillis());

        CompletionException failure = assertThrows(CompletionException.class,
                () -> federation.sendMessage(legacyControl).join());

        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals("A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED", failure.getCause().getMessage());
    }

    @Test
    void versionedHeartbeatRemainsAControlMessageWithoutMailboxDelivery() {
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        A2aFederation.RemoteIngressResult result = federation.handleIncomingRemoteMessage(
                new A2aMessage("a2a-heartbeat", A2aProtocol.MessageType.HEARTBEAT,
                        remoteNode, "remote-node-agent", localNode, null, "{}", null,
                        System.currentTimeMillis()));

        assertEquals(A2aFederation.Status.ACCEPTED, result.status());
        assertEquals("A2A_HEARTBEAT_ACCEPTED", result.reasonCode());
    }

    @Test
    void statusQueryIsRejectedBeforeLegacyControlReplyTransport() {
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, "http://127.0.0.1:1"));
        A2aFederation.RemoteIngressResult result = federation.handleIncomingRemoteMessage(
                new A2aMessage("a2a-status-query", A2aProtocol.MessageType.STATUS_QUERY,
                        remoteNode, "remote-node-agent", localNode, null, "{}", null,
                        System.currentTimeMillis()));

        assertEquals(A2aFederation.Status.REJECTED, result.status());
        assertEquals("A2A_CANONICAL_CONTROL_CONTEXT_REQUIRED", result.reasonCode());
    }

    private StructuredA2aMessageIngress ingress(
            StructuredA2aMessageIngress.CanonicalSender sender, AgentMailbox mailbox) {
        return new StructuredA2aMessageIngress(sender, new LegacyAgentMailboxProjection(),
                ignored -> mailbox);
    }

    private A2aMessage remoteMessage(AgentMessageEnvelope envelope, A2aProtocol.MessageType type) {
        return new A2aMessage(envelope.messageId().value(), type, remoteNode,
                envelope.fromAgentInstanceId().value(), localNode,
                envelope.toAgentInstanceId() == null ? null : envelope.toAgentInstanceId().value(),
                AgentMessageCodec.encode(envelope), null, System.currentTimeMillis(),
                A2aProtocol.PROTOCOL_VERSION, envelope.messageId().value(), envelope.runId().value());
    }

    private static AgentMessageEnvelope envelope(String messageId, String run) {
        Instant now = Instant.parse("2026-08-26T00:00:00Z");
        StableId source = new StableId("agent-a2a-source");
        StableId target = new StableId("agent-a2a-target");
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(messageId),
                new StableId("org-a2a-remote"), new StableId(run),
                new StableId("plan:a2a-remote:v1"), source, null, target,
                AgentMessageType.TASK_HANDOFF, null, new StableId("correlation:" + messageId),
                1, now, TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("acceptance", List.of(), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(new StableId("space-a2a-remote")),
                                Set.of("path:reports")), now.plusSeconds(300)),
                List.of(), List.of(), new StableId("delegation:" + messageId));
    }
}
