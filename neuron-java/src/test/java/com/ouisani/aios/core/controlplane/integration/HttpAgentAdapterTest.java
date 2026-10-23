package com.ouisani.aios.core.controlplane.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ouisani.aios.core.action.ActionGate;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HttpAgentAdapterTest {

    private static final StableId EXECUTOR = new StableId("executor-http");
    private static final StableId NODE = new StableId("node-http");
    private static final StableId ORG = new StableId("org-http");
    private static final StableId PROFILE = new StableId("profile-http");
    private static final StableId RUN = new StableId("run-http");
    private static final String SECRET = "stub-secret-value";
    private HttpServer server;
    private StubState stub;
    private final List<HttpAgentAdapter> adapters = new ArrayList<>();

    @BeforeEach
    void startStub() throws IOException {
        stub = new StubState();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopStub() {
        adapters.forEach(HttpAgentAdapter::close);
        if (server != null) server.stop(0);
    }

    @Test
    void localStubSupportsHealthLifecycleEventsResultArtifactsAndIdempotency() {
        HttpAgentAdapter adapter = adapter(1_000, 5_000, "stub-secret-value");

        AgentAdapter.AdapterHealth health = adapter.health(Instant.now());
        assertEquals(AgentAdapter.HealthState.AVAILABLE, health.state());
        assertEquals(0.25d, health.load());
        assertEquals(GovernanceLevel.MANAGED, adapter.describe().governanceLevel());
        assertEquals(SchemaVersion.V1_0, adapter.describe().protocolVersion());
        assertTrue(adapter.describe().flags().contains(AgentAdapter.CapabilityFlag.EVENTS));
        assertFalse(adapter.describe().flags().contains(AgentAdapter.CapabilityFlag.CHECKPOINT));

        AgentAdapter.StartRequest request = request();
        AgentAdapter.StartResult started = adapter.start(request);
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, started.status());
        assertEquals(started, adapter.start(request));
        assertEquals(1, stub.startCalls.get());

        List<AgentAdapter.AdapterEvent> first = adapter.events(RUN,
                AgentAdapter.EventCursor.initial());
        assertEquals(3, first.size(), "duplicate wire event must be ignored");
        assertEquals(AgentAdapter.AdapterRunState.SUCCEEDED, first.getLast().state());
        AgentAdapter.ActionRequest action = first.stream()
                .map(AgentAdapter.AdapterEvent::actionRequest)
                .filter(value -> value != null)
                .findFirst().orElseThrow();
        assertEquals(new StableId("cap-http"), action.capabilityId());
        assertEquals("[REDACTED]", action.inputSummary().get("api_key"));
        assertTrue(adapter.events(RUN, AgentAdapter.EventCursor.initial()).isEmpty());

        AgentAdapter.AdapterResult result = adapter.result(RUN);
        assertEquals(AgentAdapter.ResultStatus.SUCCEEDED, result.status());
        assertEquals(1, result.artifacts().size());
        assertEquals(new StableId("artifact-http"), result.artifacts().getFirst().artifactId());
        assertEquals(1, result.evidence().size());
        assertEquals(new StableId("evidence-http"), result.evidence().getFirst().evidenceId());
    }

    @Test
    void cancelIsConfirmedAndIdempotentWithoutExposingCredential() {
        HttpAgentAdapter adapter = adapter(1_000, 5_000, SECRET);
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(request()).status());

        AgentAdapter.CancelRequest cancel = new AgentAdapter.CancelRequest(
                new StableId("cancel-http"), RUN, "user requested", Instant.now());
        AgentAdapter.CancelResult first = adapter.cancel(cancel);
        assertEquals(AgentAdapter.OperationStatus.CONFIRMED, first.status());
        assertTrue(first.confirmed());
        assertEquals(AgentAdapter.OperationStatus.ALREADY_DONE, adapter.cancel(cancel).status());
        assertEquals(1, stub.cancelCalls.get());
    }

    @Test
    void expiredLeaseAndIdentityMismatchAreRejectedBeforeOrAtCallback() {
        HttpAgentAdapter adapter = adapter(1_000, 5_000, SECRET);
        AgentAdapter.StartRequest expired = request(
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2025-12-31T23:59:59.500Z"));
        AgentAdapter.StartResult rejected = adapter.start(expired);
        assertEquals("lease_expired", rejected.error().code());
        assertEquals(0, stub.startCalls.get());

        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, adapter.start(request()).status());
        stub.mode = StubMode.SPOOFED_IDENTITY;
        List<AgentAdapter.AdapterEvent> events = adapter.events(RUN,
                AgentAdapter.EventCursor.initial());
        assertEquals("executorid_mismatch", events.getFirst().envelope().payload().fields().get("code"));
        assertEquals(AgentAdapter.ResultStatus.FAILED, adapter.result(RUN).status());
        assertFalse(events.getFirst().envelope().payload().fields().containsValue(SECRET));
    }

    @Test
    void unauthorizedTimeoutDisconnectAndOutOfOrderAreStructuredFailures() {
        HttpAgentAdapter unauthorized = adapter(500, 5_000, "wrong-secret");
        AgentAdapter.StartResult unauthorizedResult = unauthorized.start(request());
        assertEquals("remote_unauthorized", unauthorizedResult.error().code());
        assertFalse(unauthorizedResult.error().message().contains(SECRET));

        HttpAgentAdapter timeout = adapter(80, 5_000, SECRET);
        stub.mode = StubMode.TIMEOUT;
        AgentAdapter.StartResult timeoutResult = timeout.start(request());
        assertEquals("transport_timeout", timeoutResult.error().code());
        assertTrue(timeoutResult.error().retryable());

        HttpAgentAdapter disconnect = adapter(500, 5_000, SECRET);
        stub.mode = StubMode.DISCONNECT;
        AgentAdapter.StartResult disconnectResult = disconnect.start(request());
        assertEquals("transport_io_failure", disconnectResult.error().code());

        HttpAgentAdapter outOfOrder = adapter(500, 5_000, SECRET);
        stub.mode = StubMode.OUT_OF_ORDER;
        assertEquals(AgentAdapter.OperationStatus.ACCEPTED, outOfOrder.start(request()).status());
        List<AgentAdapter.AdapterEvent> events = outOfOrder.events(RUN,
                AgentAdapter.EventCursor.initial());
        assertEquals("event_sequence_out_of_order",
                events.getLast().envelope().payload().fields().get("code"));
        assertEquals(AgentAdapter.ResultStatus.FAILED, outOfOrder.result(RUN).status());
    }

    @Test
    void externalAdapterCannotClaimGovernedOrRecoverableAndCheckpointIsExplicit() {
        HttpAgentAdapter adapter = adapter(500, 5_000, SECRET);
        AgentAdapter.OperationResult checkpoint = adapter.checkpoint(
                new AgentAdapter.CheckpointRequest(new StableId("cp-key"), RUN,
                        new StableId("checkpoint-http"), Instant.now()));
        assertEquals("checkpoint_unsupported", checkpoint.error().code());
        assertThrows(IllegalArgumentException.class, () -> new HttpAgentAdapter(
                EXECUTOR, NODE, endpoint(), new HttpAgentAdapter.SecretRef("env:stub"),
                ref -> SECRET, List.of(capability()), GovernanceLevel.GOVERNED,
                limits(), Duration.ofMillis(500), Duration.ofMillis(500),
                Duration.ofSeconds(5), 0));
        assertThrows(IllegalArgumentException.class, () -> new HttpAgentAdapter(
                EXECUTOR, NODE, endpoint(), new HttpAgentAdapter.SecretRef("env:stub"),
                ref -> SECRET, List.of(capability()), GovernanceLevel.RECOVERABLE,
                limits(), Duration.ofMillis(500), Duration.ofMillis(500),
                Duration.ofSeconds(5), 0));
    }

    @Test
    void endpointRejectsQueryCredentialsAndSecretRefOnlyCarriesAReference() {
        assertThrows(IllegalArgumentException.class, () -> new HttpAgentAdapter(
                EXECUTOR, NODE, URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                        + "/?token=secret"), new HttpAgentAdapter.SecretRef("env:stub"),
                ref -> SECRET, List.of(capability()), GovernanceLevel.MANAGED, limits(),
                Duration.ofMillis(500), Duration.ofMillis(500), Duration.ofSeconds(5), 0));
        HttpAgentAdapter.SecretRef ref = new HttpAgentAdapter.SecretRef("env:agent-token");
        assertEquals("env:agent-token", ref.key());
        assertNotEquals(SECRET, ref.key());
    }

    private HttpAgentAdapter adapter(long requestTimeoutMillis, long taskTimeoutMillis,
                                     String secret) {
        HttpAgentAdapter adapter = new HttpAgentAdapter(EXECUTOR, NODE, endpoint(),
                new HttpAgentAdapter.SecretRef("env:stub"), ref -> secret,
                List.of(capability()), GovernanceLevel.MANAGED, limits(),
                Duration.ofMillis(500), Duration.ofMillis(requestTimeoutMillis),
                Duration.ofMillis(taskTimeoutMillis), 0);
        adapters.add(adapter);
        return adapter;
    }

    private URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static AgentAdapter.AdapterLimits limits() {
        return new AgentAdapter.AdapterLimits(4, 16, 60_000);
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(new StableId("cap-http"), "http-agent",
                SchemaVersion.V1_0, Set.of("inspect"), GovernanceLevel.MANAGED);
    }

    private static AgentAdapter.StartRequest request() {
        return request(Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2030-01-01T00:00:00Z"));
    }

    private static AgentAdapter.StartRequest request(Instant requestedAt, Instant leaseExpiry) {
        StableId assignmentId = new StableId("assignment-http");
        ExecutorAssignment assignment = new ExecutorAssignment(assignmentId, ORG, PROFILE, EXECUTOR,
                1, requestedAt.minusSeconds(1), Instant.parse("2030-01-01T00:00:00Z"));
        AssignmentLease lease = new AssignmentLease(new StableId("lease-http"), assignmentId,
                RUN, requestedAt.minusSeconds(1), leaseExpiry, null);
        AgentInstanceRef instance = new AgentInstanceRef(new StableId("instance-http"), RUN,
                PROFILE, new StableId("role-http"), EXECUTOR);
        return new AgentAdapter.StartRequest(new StableId("start-http"), RUN, assignment, lease,
                instance, new AgentAdapter.Budget(30_000, 10, 1_000_000),
                new AgentAdapter.ResourceScope(new ResourceSpaceRef("space-http"),
                        new PolicySetRef("policy-http", 1), Set.of("inspect")),
                Map.of("prompt", "offline stub request"), requestedAt);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (!"Bearer ".concat(SECRET).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            write(exchange, 401, "{\"error\":{\"code\":\"unauthorized\",\"message\":\"do not echo "
                    + SECRET + "\"}}" );
            return;
        }
        if (stub.mode == StubMode.DISCONNECT) {
            exchange.close();
            return;
        }
        if (stub.mode == StubMode.TIMEOUT && "/runs".equals(path)) {
            try { Thread.sleep(500); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
            return;
        }
        if ("GET".equals(method) && "/health".equals(path)) {
            write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-http\","
                    + "\"state\":\"AVAILABLE\",\"load\":0.25,\"message\":\"stub\"}");
            return;
        }
        if ("POST".equals(method) && "/runs".equals(path)) {
            stub.startCalls.incrementAndGet();
            write(exchange, 202, "{\"schemaVersion\":\"1.0\",\"status\":\"ACCEPTED\","
                    + "\"executorId\":\"executor-http\",\"nodeId\":\"node-http\","
                    + "\"leaseId\":\"lease-http\",\"runId\":\"run-http\","
                    + "\"state\":\"STARTING\"}");
            return;
        }
        if (path.endsWith("/events") && "GET".equals(method)) {
            if (stub.mode == StubMode.SPOOFED_IDENTITY) {
                write(exchange, 200, "[" + event("e-spoof", 1, "other-executor", "RUNNING", false) + "]");
            } else if (stub.mode == StubMode.OUT_OF_ORDER) {
                write(exchange, 200, "[" + event("e-two", 2, "executor-http", "RUNNING", false)
                        + "," + event("e-one", 1, "executor-http", "RUNNING", false) + "]");
            } else {
                write(exchange, 200, "[" + event("e-one", 1, "executor-http", "RUNNING", false)
                        + "," + event("e-two", 2, "executor-http", "RUNNING", true)
                        + "," + event("e-two", 2, "executor-http", "RUNNING", true)
                        + "," + event("e-three", 3, "executor-http", "SUCCEEDED", false) + "]");
            }
            return;
        }
        if (path.endsWith("/result") && "GET".equals(method)) {
            write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-http\","
                    + "\"nodeId\":\"node-http\",\"leaseId\":\"lease-http\",\"runId\":\"run-http\","
                    + "\"status\":\"SUCCEEDED\","
                    + "\"summary\":\"stub complete\",\"artifacts\":[{\"artifactId\":\"artifact-http\","
                    + "\"kind\":\"text\",\"locator\":\"artifact.txt\",\"digest\":\"sha256:a\"}],"
                    + "\"evidence\":[{\"evidenceId\":\"evidence-http\",\"kind\":\"test\","
                    + "\"digest\":\"sha256:e\"}]}" );
            return;
        }
        if (path.endsWith("/cancel") && "POST".equals(method)) {
            stub.cancelCalls.incrementAndGet();
            write(exchange, 200, "{\"schemaVersion\":\"1.0\",\"executorId\":\"executor-http\","
                    + "\"nodeId\":\"node-http\",\"leaseId\":\"lease-http\","
                    + "\"status\":\"CONFIRMED\",\"runId\":\"run-http\","
                    + "\"confirmed\":true}");
            return;
        }
        write(exchange, 404, "{\"error\":{\"code\":\"not_found\",\"message\":\"not found\"}}");
    }

    private static String event(String eventId, int sequence, String executor, String state,
                                boolean action) {
        String actionJson = action ? ",\"actionRequest\":{\"actionId\":\"action-http\","
                + "\"idempotencyKey\":\"action-key-http\",\"capabilityId\":\"cap-http\","
                + "\"operation\":\"inspect\",\"actionDigest\":\"sha256:http\","
                + "\"inputSummary\":{\"api_key\":\"" + SECRET + "\"}}" : "";
        String kind = action ? "agent.action_requested" : "agent.progress";
        return "{\"schemaVersion\":\"1.0\",\"eventId\":\"" + eventId + "\","
                + "\"type\":\"AGENT_INSTANCE_PROGRESS\",\"sequence\":" + sequence
                + ",\"timestamp\":\"2026-01-01T00:00:01Z\",\"traceId\":\"trace-http\","
                + "\"executorId\":\"" + executor + "\",\"runId\":\"run-http\","
                + "\"nodeId\":\"node-http\",\"leaseId\":\"lease-http\","
                + "\"organizationId\":\"org-http\",\"agentProfileId\":\"profile-http\","
                + "\"agentInstanceId\":\"instance-http\",\"resourceSpaceId\":\"space-http\","
                + "\"state\":\"" + state + "\",\"message\":\"progress\","
                + "\"payload\":{\"kind\":\"" + kind + "\",\"fields\":{}}" + actionJson + "}";
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private enum StubMode {
        NORMAL,
        SPOOFED_IDENTITY,
        OUT_OF_ORDER,
        TIMEOUT,
        DISCONNECT
    }

    private static final class StubState {
        private volatile StubMode mode = StubMode.NORMAL;
        private final AtomicInteger startCalls = new AtomicInteger();
        private final AtomicInteger cancelCalls = new AtomicInteger();
    }
}
