package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ControlPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Canonical-only outbound A2A sender and restart-safe event boundary. */
class StructuredA2aRemoteSenderTest {

    private static final String SECRET = "a2a-egress-test-secret";
    private static final Instant NOW = Instant.parse("2026-08-26T13:00:00Z");

    @TempDir
    Path tempDir;

    private final A2aFederation federation = A2aFederation.getInstance();

    @AfterEach
    void tearDown() {
        federation.clearRemoteBoundary(null);
        federation.configureStructuredMessageIngress(null);
    }

    @Test
    void canonicalEnvelopeIsSignedClaimedAndDuplicateAfterRepositoryRestart() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> signature = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server.createContext(A2aProtocol.HTTP_ENDPOINT, exchange -> {
            requests.incrementAndGet();
            signature.set(exchange.getRequestHeaders().getFirst("X-A2A-Signature"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        server.start();

        String localNode = "node-egress-local-" + UUID.randomUUID();
        String remoteNode = "node-egress-remote-" + UUID.randomUUID();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        SqliteA2aRemoteBoundaryRepository firstLedger = repository();
        federation.setLocalNodeId(localNode);
        federation.configureRemoteBoundary(firstLedger, ref -> "env:A2A_EGRESS_KEY".equals(ref)
                ? SECRET : null);
        assertEquals(A2aFederation.RegistrationStatus.ACCEPTED,
                federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode, endpoint,
                        "env:A2A_EGRESS_KEY")).status());

        AtomicInteger canonicalSends = new AtomicInteger();
        StructuredA2aRemoteSender sender = sender(firstLedger, (message, source) -> {
            canonicalSends.incrementAndGet();
            assertEquals("a2a-remote-egress", source);
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        });
        AgentMessageEnvelope message = envelope("a2a-egress-message", "a2a-egress-run");

        StructuredA2aRemoteSender.SendResult sent = sender.send(message, remoteNode).join();

        assertEquals(StructuredA2aRemoteSender.SendStatus.SENT, sent.status(), sent.reasonCode());
        assertEquals(1, requests.get());
        assertEquals(1, canonicalSends.get());
        assertTrue(signature.get().startsWith("A2A-HMAC-SHA256 "));
        assertTrue(body.get().contains("\"type\":\"AGENT_MESSAGE\""));
        assertTrue(body.get().contains(message.messageId().value()));
        assertFalse(body.get().contains(SECRET));
        assertEquals(SqliteA2aRemoteBoundaryRepository.EventState.ACCEPTED,
                firstLedger.findEvent(message.messageId().value()).orElseThrow().state());

        // A new repository and sender model a second process using the same DB.
        SqliteA2aRemoteBoundaryRepository restartedLedger = repository();
        federation.configureRemoteBoundary(restartedLedger, ignored -> SECRET);
        StructuredA2aRemoteSender restartedSender = sender(restartedLedger,
                (ignored, source) -> {
                    canonicalSends.incrementAndGet();
                    return new AgentMessageService.SendResult(
                            AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
                });

        StructuredA2aRemoteSender.SendResult duplicate = restartedSender.send(message, remoteNode).join();

        assertEquals(StructuredA2aRemoteSender.SendStatus.DUPLICATE, duplicate.status());
        assertEquals(1, requests.get(), "accepted event must not be sent twice");
        assertEquals(1, canonicalSends.get(), "duplicate claim must precede canonical send");
        server.stop(0);
    }

    @Test
    void canonicalRejectionNeverReachesHttpAndEventIsRejected() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext(A2aProtocol.HTTP_ENDPOINT, exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        server.start();
        try {
            String localNode = "node-egress-deny-local-" + UUID.randomUUID();
            String remoteNode = "node-egress-deny-remote-" + UUID.randomUUID();
            SqliteA2aRemoteBoundaryRepository ledger = repository();
            federation.setLocalNodeId(localNode);
            federation.configureRemoteBoundary(ledger, ignored -> SECRET);
            federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode,
                    "http://127.0.0.1:" + server.getAddress().getPort(), "env:A2A_KEY"));
            AgentMessageEnvelope message = envelope("a2a-egress-denied", "a2a-egress-deny-run");
            StructuredA2aRemoteSender sender = sender(ledger, (ignored, source) ->
                    new AgentMessageService.SendResult(AgentMessageService.Outcome.REJECTED,
                            message.messageId(), "A2A_POLICY_DENIED"));

            StructuredA2aRemoteSender.SendResult result = sender.send(message, remoteNode).join();

            assertEquals(StructuredA2aRemoteSender.SendStatus.REJECTED, result.status());
            assertEquals("A2A_POLICY_DENIED", result.reasonCode());
            assertEquals(0, requests.get());
            assertEquals(SqliteA2aRemoteBoundaryRepository.EventState.REJECTED,
                    ledger.findEvent(message.messageId().value()).orElseThrow().state());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void eventIdCannotBeReusedForAnotherRunBeforeCanonicalSender() {
        String localNode = "node-egress-scope-local-" + UUID.randomUUID();
        String remoteNode = "node-egress-scope-remote-" + UUID.randomUUID();
        SqliteA2aRemoteBoundaryRepository ledger = repository();
        federation.setLocalNodeId(localNode);
        federation.configureRemoteBoundary(ledger, ignored -> SECRET);
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode,
                "http://127.0.0.1:1", "env:A2A_KEY"));
        AtomicInteger canonicalSends = new AtomicInteger();
        StructuredA2aRemoteSender sender = sender(ledger, (message, source) -> {
            canonicalSends.incrementAndGet();
            return new AgentMessageService.SendResult(
                    AgentMessageService.Outcome.SENT, message.messageId(), "MESSAGE_PUBLISHED");
        });
        AgentMessageEnvelope first = envelope("a2a-egress-scope-event", "a2a-egress-run-a");
        AgentMessageEnvelope second = envelope("a2a-egress-scope-event", "a2a-egress-run-b");

        // No network is required to establish the durable claim; the first
        // transport will remain pending after the bounded connection failure.
        sender.send(first, remoteNode).join();
        StructuredA2aRemoteSender.SendResult conflict = sender.send(second, remoteNode).join();

        assertEquals(StructuredA2aRemoteSender.SendStatus.REJECTED, conflict.status());
        assertEquals("A2A_EVENT_ID_REUSED_ACROSS_SCOPE", conflict.reasonCode());
        assertEquals(1, canonicalSends.get());
    }

    @Test
    void legacyActionBearingFederationSenderCannotBypassCanonicalBoundary() {
        String localNode = "node-egress-legacy-local-" + UUID.randomUUID();
        String remoteNode = "node-egress-legacy-remote-" + UUID.randomUUID();
        SqliteA2aRemoteBoundaryRepository ledger = repository();
        federation.setLocalNodeId(localNode);
        federation.configureRemoteBoundary(ledger, ignored -> SECRET);
        federation.registerRemoteNode(new A2aNodeDescriptor(remoteNode,
                "http://127.0.0.1:1", "env:A2A_KEY"));
        AgentMessageEnvelope envelope = envelope("a2a-egress-legacy", "a2a-egress-legacy-run");
        A2aMessage wire = new A2aMessage(envelope.messageId().value(),
                A2aProtocol.MessageType.AGENT_MESSAGE, localNode,
                envelope.fromAgentInstanceId().value(), remoteNode, null,
                AgentMessageCodec.encode(envelope), null, NOW.toEpochMilli(),
                A2aProtocol.PROTOCOL_VERSION, envelope.messageId().value(), envelope.runId().value());

        CompletionException failure = org.junit.jupiter.api.Assertions.assertThrows(
                CompletionException.class, () -> federation.sendMessage(wire).join());

        assertEquals("A2A_CANONICAL_EGRESS_REQUIRED", failure.getCause().getMessage());
        assertTrue(ledger.findEvent(envelope.messageId().value()).isEmpty());
    }

    private StructuredA2aRemoteSender sender(SqliteA2aRemoteBoundaryRepository ledger,
                                             StructuredA2aRemoteSender.CanonicalSender sender) {
        return new StructuredA2aRemoteSender(federation, sender, ledger, Clock.fixed(NOW,
                java.time.ZoneOffset.UTC));
    }

    private SqliteA2aRemoteBoundaryRepository repository() {
        return new SqliteA2aRemoteBoundaryRepository(new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("a2a-egress.sqlite3"))));
    }

    private static AgentMessageEnvelope envelope(String messageId, String runId) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(messageId),
                new StableId("org-a2a-egress"), new StableId(runId),
                new StableId("plan:a2a-egress:v1"), new StableId("agent-a2a-egress-source"),
                new StableId("role-a2a-egress-target"), null, AgentMessageType.CONTROL, null,
                new StableId("correlation:" + messageId), 1, NOW, ControlPayload.TYPE,
                new ControlPayload("status", "remote egress test"), List.of(), List.of(), null);
    }
}
