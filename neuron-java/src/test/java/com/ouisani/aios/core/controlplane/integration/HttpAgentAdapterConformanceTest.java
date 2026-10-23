package com.ouisani.aios.core.controlplane.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapterConformanceTestBase;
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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

class HttpAgentAdapterConformanceTest extends AgentAdapterConformanceTestBase {

    private static final StableId EXECUTOR = new StableId("executor-conformance-http");
    private static final StableId NODE = new StableId("node-conformance-http");
    private static final StableId ORG = new StableId("org-conformance");
    private static final StableId PROFILE = new StableId("profile-conformance");
    private static final StableId RUN = new StableId("run-conformance-http");
    private static final String SECRET = "conformance-secret";
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Override
    protected Fixture fixture(boolean blocking) {
        HttpAgentAdapter adapter = new HttpAgentAdapter(EXECUTOR, NODE, endpoint(),
                new HttpAgentAdapter.SecretRef("env:conformance-agent"), ref -> SECRET,
                List.of(capability()), GovernanceLevel.MANAGED,
                new AgentAdapter.AdapterLimits(4, 16, 60_000),
                java.time.Duration.ofMillis(500), java.time.Duration.ofMillis(500),
                java.time.Duration.ofSeconds(5), 0);
        AgentAdapter.StartRequest request = request(
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2030-01-01T00:00:00Z"),
                "start-conformance-http");
        AgentAdapter.StartRequest expired = request(
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2025-12-31T23:59:59.500Z"), "start-expired-http");
        return new Fixture("HttpAgentAdapter", adapter, request, expired, SECRET, true,
                adapter::close);
    }

    private URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(new StableId("cap-conformance-http"),
                "http-conformance", SchemaVersion.V1_0, Set.of("inspect"),
                GovernanceLevel.MANAGED);
    }

    private static AgentAdapter.StartRequest request(Instant requestedAt, Instant leaseExpiry,
                                                      String key) {
        StableId assignmentId = new StableId("assignment-conformance-http");
        ExecutorAssignment assignment = new ExecutorAssignment(assignmentId, ORG, PROFILE,
                EXECUTOR, 1, requestedAt.minusSeconds(1), Instant.parse("2030-01-01T00:00:00Z"));
        AssignmentLease lease = new AssignmentLease(new StableId("lease-conformance-http"),
                assignmentId, RUN, requestedAt.minusSeconds(1), leaseExpiry, null);
        AgentInstanceRef instance = new AgentInstanceRef(new StableId("instance-conformance-http"),
                RUN, PROFILE, new StableId("role-conformance"), EXECUTOR);
        return new AgentAdapter.StartRequest(new StableId(key), RUN, assignment, lease, instance,
                new AgentAdapter.Budget(30_000, 20, 1_000_000),
                new AgentAdapter.ResourceScope(new ResourceSpaceRef("space-conformance"),
                        new PolicySetRef("policy-conformance", 1), Set.of("inspect")),
                Map.of("prompt", "conformance prompt"), requestedAt);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (!("Bearer " + SECRET).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            write(exchange, 401, "{\"error\":{\"code\":\"unauthorized\",\"message\":\"unauthorized\"}}");
            return;
        }
        if ("POST".equals(method) && "/runs".equals(path)) {
            write(exchange, 202, "{\"schemaVersion\":\"1.0\",\"status\":\"ACCEPTED\","
                    + "\"executorId\":\"executor-conformance-http\","
                    + "\"nodeId\":\"node-conformance-http\","
                    + "\"leaseId\":\"lease-conformance-http\","
                    + "\"runId\":\"run-conformance-http\",\"state\":\"STARTING\"}");
            return;
        }
        if ("GET".equals(method) && path.endsWith("/events")) {
            write(exchange, 200, "[" + event("event-http-one", 1, "RUNNING", false)
                    + "," + event("event-http-two", 2, "RUNNING", true)
                    + "," + event("event-http-three", 3, "SUCCEEDED", false) + "]");
            return;
        }
        if ("GET".equals(method) && path.endsWith("/result")) {
            write(exchange, 200, "{\"schemaVersion\":\"1.0\","
                    + "\"executorId\":\"executor-conformance-http\","
                    + "\"nodeId\":\"node-conformance-http\","
                    + "\"leaseId\":\"lease-conformance-http\","
                    + "\"runId\":\"run-conformance-http\",\"status\":\"SUCCEEDED\","
                    + "\"summary\":\"remote conformance result\","
                    + "\"artifacts\":[{\"artifactId\":\"artifact-conformance-http\","
                    + "\"kind\":\"text\",\"locator\":\"artifact.txt\","
                    + "\"digest\":\"sha256:artifact\"}],"
                    + "\"evidence\":[{\"evidenceId\":\"evidence-conformance-http\","
                    + "\"kind\":\"test\",\"digest\":\"sha256:evidence\"}]}" );
            return;
        }
        if ("POST".equals(method) && path.endsWith("/cancel")) {
            write(exchange, 200, "{\"schemaVersion\":\"1.0\","
                    + "\"executorId\":\"executor-conformance-http\","
                    + "\"nodeId\":\"node-conformance-http\","
                    + "\"leaseId\":\"lease-conformance-http\","
                    + "\"runId\":\"run-conformance-http\","
                    + "\"status\":\"CONFIRMED\",\"confirmed\":true}");
            return;
        }
        if ("GET".equals(method) && "/health".equals(path)) {
            write(exchange, 200, "{\"schemaVersion\":\"1.0\","
                    + "\"executorId\":\"executor-conformance-http\","
                    + "\"state\":\"AVAILABLE\",\"load\":0.1}");
            return;
        }
        write(exchange, 404, "{\"error\":{\"code\":\"not_found\",\"message\":\"not found\"}}");
    }

    private static String event(String eventId, int sequence, String state, boolean action) {
        String actionJson = action ? ",\"actionRequest\":{\"actionId\":\"action-http\","
                + "\"idempotencyKey\":\"action-key-http\","
                + "\"capabilityId\":\"cap-conformance-http\",\"operation\":\"inspect\","
                + "\"actionDigest\":\"sha256:conformance-http\","
                + "\"inputSummary\":{\"token\":\"" + SECRET + "\"}}" : "";
        return "{\"schemaVersion\":\"1.0\",\"eventId\":\"" + eventId + "\","
                + "\"type\":\"AGENT_INSTANCE_PROGRESS\",\"sequence\":" + sequence
                + ",\"timestamp\":\"2026-01-01T00:00:01Z\",\"traceId\":\"trace-http\","
                + "\"executorId\":\"executor-conformance-http\","
                + "\"runId\":\"run-conformance-http\",\"nodeId\":\"node-conformance-http\","
                + "\"leaseId\":\"lease-conformance-http\","
                + "\"organizationId\":\"org-conformance\","
                + "\"agentProfileId\":\"profile-conformance\","
                + "\"agentInstanceId\":\"instance-conformance-http\","
                + "\"resourceSpaceId\":\"space-conformance\",\"state\":\"" + state + "\","
                + "\"message\":\"remote progress\",\"payload\":{\"kind\":\"agent.progress\","
                + "\"fields\":{}}" + actionJson + "}";
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
