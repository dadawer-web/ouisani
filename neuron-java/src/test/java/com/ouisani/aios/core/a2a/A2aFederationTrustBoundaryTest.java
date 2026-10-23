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
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.team.AgentMailbox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HTTP callback trust and cross-process event idempotency proof. */
class A2aFederationTrustBoundaryTest {

    private static final String SECRET = "local-test-a2a-trust-secret";
    private static final Instant CREATED = Instant.parse("2026-08-26T12:00:00Z");

    @TempDir
    Path tempDir;

    private final A2aFederation federation = A2aFederation.getInstance();

    @AfterEach
    void tearDown() {
        federation.configureStructuredMessageIngress(null);
        federation.clearRemoteBoundary(null);
        federation.configureLegacyA2aCompatibility(false);
    }

    @Test
    void signatureIsRequiredAndRegistrationAnchorSurvivesProcessRestart() {
        String localNode = "node-a2a-trust-local-" + UUID.randomUUID();
        String remoteNode = "node-a2a-trust-remote-" + UUID.randomUUID();
        federation.setLocalNodeId(localNode);
        SqliteA2aRemoteBoundaryRepository firstRepository = repository();
        federation.configureRemoteBoundary(firstRepository, ref ->
                "env:A2A_REMOTE_KEY".equals(ref) ? SECRET : null);
        assertEquals(A2aFederation.RegistrationStatus.ACCEPTED,
                federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode,
                        "http://127.0.0.1:19091", "env:A2A_REMOTE_KEY")).status());

        AtomicInteger sends = new AtomicInteger();
        federation.configureStructuredMessageIngress(ingress(sends));
        A2aMessage message = remoteMessage(remoteNode, localNode,
                envelope("remote-trust-event", "remote-trust-run"));

        assertEquals("A2A_SIGNATURE_INVALID",
                federation.handleIncomingRemoteMessage(message, "A2A-HMAC-SHA256 invalid").reasonCode());
        assertEquals(0, sends.get());

        A2aFederation.RemoteIngressResult accepted = federation.handleIncomingRemoteMessage(
                message, A2aTrustAnchorSigner.sign(message, SECRET));
        assertEquals(A2aFederation.Status.ACCEPTED, accepted.status());
        assertEquals(1, sends.get());

        // A new repository object represents a new process.  The node and
        // accepted event are loaded from the same SQLite file, not a map.
        federation.clearRemoteBoundary(firstRepository);
        SqliteA2aRemoteBoundaryRepository restartedRepository = repository();
        federation.configureRemoteBoundary(restartedRepository, ref -> SECRET);
        federation.configureStructuredMessageIngress(ingress(sends));
        A2aFederation.RemoteIngressResult duplicate = federation.handleIncomingRemoteMessage(
                message, A2aTrustAnchorSigner.sign(message, SECRET));

        assertEquals(A2aFederation.Status.DUPLICATE, duplicate.status());
        assertEquals(1, sends.get());
        assertEquals(1, federation.remoteNodeCount());
    }

    @Test
    void sameEventIdWithDifferentRunIsRejectedBeforeCanonicalIngress() {
        String localNode = "node-a2a-scope-local-" + UUID.randomUUID();
        String remoteNode = "node-a2a-scope-remote-" + UUID.randomUUID();
        federation.setLocalNodeId(localNode);
        SqliteA2aRemoteBoundaryRepository repository = repository();
        federation.configureRemoteBoundary(repository, ignored -> SECRET);
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode,
                "http://127.0.0.1:19092", "env:A2A_REMOTE_KEY"));
        AtomicInteger sends = new AtomicInteger();
        federation.configureStructuredMessageIngress(ingress(sends));

        AgentMessageEnvelope first = envelope("remote-scope-event", "remote-scope-run-a");
        AgentMessageEnvelope second = envelope("remote-scope-event", "remote-scope-run-b");
        A2aMessage firstMessage = remoteMessage(remoteNode, localNode, first);
        assertEquals(A2aFederation.Status.ACCEPTED,
                federation.handleIncomingRemoteMessage(firstMessage,
                        A2aTrustAnchorSigner.sign(firstMessage, SECRET)).status());
        A2aMessage secondMessage = remoteMessage(remoteNode, localNode, second);
        A2aFederation.RemoteIngressResult reused = federation.handleIncomingRemoteMessage(
                secondMessage, A2aTrustAnchorSigner.sign(secondMessage, SECRET));

        assertEquals("A2A_EVENT_ID_REUSED_ACROSS_SCOPE", reused.reasonCode());
        assertEquals(1, sends.get());
    }

    @Test
    void endpointRegistrationWithoutTrustAnchorIsRejectedByPersistentBoundary() {
        SqliteA2aRemoteBoundaryRepository repository = repository();
        federation.configureRemoteBoundary(repository, ignored -> SECRET);
        try {
            federation.registerRemoteNode(new A2aNodeDescriptor(
                    "remote-node-without-anchor", "http://127.0.0.1:19093"));
        } catch (IllegalArgumentException expected) {
            assertEquals("A2A_TRUST_ANCHOR_REQUIRED", expected.getMessage());
            return;
        }
        throw new AssertionError("unanchored registration unexpectedly succeeded");
    }

    private StructuredA2aMessageIngress ingress(AtomicInteger sends) {
        AgentMailbox mailbox = new AgentMailbox("agent-a2a-trust-target");
        return new StructuredA2aMessageIngress((message, source) -> {
            sends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        }, new LegacyAgentMailboxProjection(), ignored -> mailbox);
    }

    private SqliteA2aRemoteBoundaryRepository repository() {
        return new SqliteA2aRemoteBoundaryRepository(new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("a2a-trust.sqlite3"))));
    }

    private static A2aMessage remoteMessage(String remoteNode, String localNode,
                                             AgentMessageEnvelope envelope) {
        return new A2aMessage(envelope.messageId().value(), A2aProtocol.MessageType.TASK_DELEGATE,
                remoteNode, envelope.fromAgentInstanceId().value(), localNode,
                envelope.toAgentInstanceId().value(), AgentMessageCodec.encode(envelope), null,
                CREATED.toEpochMilli(), A2aProtocol.PROTOCOL_VERSION,
                envelope.messageId().value(), envelope.runId().value());
    }

    private static AgentMessageEnvelope envelope(String messageId, String runId) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(messageId),
                new StableId("org-a2a-trust"), new StableId(runId),
                new StableId("plan:a2a-trust:v1"), new StableId("agent-a2a-trust-source"),
                null, new StableId("agent-a2a-trust-target"), AgentMessageType.TASK_HANDOFF,
                null, new StableId("correlation:" + messageId), 1, CREATED,
                TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("acceptance", List.of(), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(
                                new StableId("space-a2a-trust")), Set.of("path:reports")),
                        CREATED.plusSeconds(300)),
                List.of(), List.of(), new StableId("delegation:" + messageId));
    }
}
