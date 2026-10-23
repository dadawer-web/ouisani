package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.TaskHandoffPayload;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Local-only proof of bounded and metadata-preserving remote A2A transport. */
class A2aRemoteHttpTransportTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void successfulSendCarriesExplicitIdentityRunAndSchemaWithoutUrlToken() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> eventId = new AtomicReference<>();
        AtomicReference<String> runId = new AtomicReference<>();
        AtomicReference<String> signature = new AtomicReference<>();
        server = server(exchange -> {
            path.set(exchange.getRequestURI().getRawPath());
            body.set(new String(exchange.getRequestBody().readAllBytes()));
            eventId.set(exchange.getRequestHeaders().getFirst("X-A2A-Event-Id"));
            runId.set(exchange.getRequestHeaders().getFirst("X-A2A-Run-Id"));
            signature.set(exchange.getRequestHeaders().getFirst("X-A2A-Signature"));
            exchange.sendResponseHeaders(202, 0);
            exchange.close();
        });

        AgentMessageEnvelope envelope = envelope("remote-event-success", new StableId("run-remote-success"));
        A2aMessage message = transportMessage(envelope);
        A2aRemoteHttpTransport.SendResult result = transport(0).send(
                baseUrl(), message, "A2A-HMAC-SHA256 test-signature");

        assertEquals(A2aRemoteHttpTransport.Status.ACCEPTED, result.status());
        assertEquals(1, result.attempts());
        assertEquals("/api/a2a/message", path.get());
        assertEquals(envelope.messageId().value(), eventId.get());
        assertEquals(envelope.runId().value(), runId.get());
        assertEquals("A2A-HMAC-SHA256 test-signature", signature.get());
        assertTrue(body.get().contains("\"schemaVersion\":\"1.0\""));
        assertFalse(body.get().contains("token="));
        assertFalse(body.get().contains("SECRET"));
    }

    @Test
    void transientHttpFailureUsesOnlyBoundedRetry() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = server(exchange -> {
            int attempt = requests.incrementAndGet();
            exchange.sendResponseHeaders(attempt == 1 ? 503 : 204, -1);
            exchange.close();
        });

        A2aRemoteHttpTransport.SendResult result = transport(1).send(
                baseUrl(), transportMessage(envelope("remote-event-retry", new StableId("run-remote-retry"))));

        assertEquals(A2aRemoteHttpTransport.Status.ACCEPTED, result.status());
        assertEquals(2, result.attempts());
        assertEquals(2, requests.get());
    }

    @Test
    void unauthorizedResponseDoesNotRetry() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = server(exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });

        A2aRemoteHttpTransport.SendResult result = transport(2).send(
                baseUrl(), transportMessage(envelope("remote-event-unauthorized", new StableId("run-remote-unauthorized"))));

        assertEquals(A2aRemoteHttpTransport.Status.REJECTED, result.status());
        assertEquals("A2A_REMOTE_UNAUTHORIZED", result.reasonCode());
        assertEquals(1, result.attempts());
        assertEquals(1, requests.get());
    }

    @Test
    void requestTimeoutIsReturnedAsFailClosedResult() throws Exception {
        server = server(exchange -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        A2aRemoteHttpTransport.SendResult result = new A2aRemoteHttpTransport(
                java.net.http.HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(100)).build(),
                Duration.ofMillis(50), Duration.ofMillis(100), 0).send(
                        baseUrl(), transportMessage(envelope("remote-event-timeout", new StableId("run-remote-timeout"))));

        assertEquals(A2aRemoteHttpTransport.Status.TIMEOUT, result.status());
        assertTrue(result.reasonCode().startsWith("A2A_"));
        assertEquals(1, result.attempts());
    }

    @Test
    void endpointWithQueryCredentialsIsRejectedBeforeAnyRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = server(exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });

        A2aRemoteHttpTransport.SendResult result = transport(0).send(
                baseUrl() + "?token=not-allowed",
                transportMessage(envelope("remote-event-endpoint", new StableId("run-remote-endpoint"))));

        assertEquals(A2aRemoteHttpTransport.Status.REJECTED, result.status());
        assertEquals("A2A_ENDPOINT_INVALID", result.reasonCode());
        assertEquals(0, result.attempts());
        assertEquals(0, requests.get());
    }

    private A2aRemoteHttpTransport transport(int retries) {
        return new A2aRemoteHttpTransport(
                java.net.http.HttpClient.newHttpClient(),
                Duration.ofSeconds(1), Duration.ofSeconds(3), retries);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private HttpServer server(com.sun.net.httpserver.HttpHandler handler) throws Exception {
        HttpServer value = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        value.createContext("/api/a2a/message", handler);
        value.start();
        return value;
    }

    private static A2aMessage transportMessage(AgentMessageEnvelope envelope) {
        return new A2aMessage(envelope.messageId().value(), A2aProtocol.MessageType.TASK_DELEGATE,
                "node-local", "agent-remote-source", "node-remote", "agent-remote-target",
                AgentMessageCodec.encode(envelope), null, System.currentTimeMillis(),
                A2aProtocol.PROTOCOL_VERSION, envelope.messageId().value(), envelope.runId().value());
    }

    private static AgentMessageEnvelope envelope(String messageId, StableId runId) {
        StableId organizationId = new StableId("org-remote-test");
        StableId source = new StableId("agent-remote-source");
        StableId target = new StableId("agent-remote-target");
        Instant now = Instant.parse("2026-08-26T00:00:00Z");
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(messageId),
                organizationId, runId, new StableId("plan:remote-test:v1"), source, null, target,
                AgentMessageType.TASK_HANDOFF, null, new StableId("correlation:" + messageId), 1, now,
                TaskHandoffPayload.TYPE,
                new TaskHandoffPayload("acceptance", List.of(), Set.of("read"),
                        new DelegationResourceScope(new ResourceSpaceRef(new StableId("space-remote-test")),
                                Set.of("path:reports")), now.plusSeconds(300)),
                List.of(), List.of(), new StableId("delegation:" + messageId));
    }
}
