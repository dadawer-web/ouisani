package com.ouisani.aios.core.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.mcp.McpClient;
import com.ouisani.aios.core.mcp.McpHttpTransport;
import com.ouisani.aios.core.mcp.McpClientRegistry;
import com.ouisani.aios.core.mcp.McpConfigManager;
import com.ouisani.aios.core.mcp.McpStdioTransport;
import com.ouisani.aios.core.mcp.McpTransport;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.SessionLifecycle;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary tests for the generic MCP client request seam.
 *
 * <p>A JSON-RPC tools/call is a real side effect even when it is transported
 * through a client object.  The compatibility request method must reject it
 * before it allocates a pending request or touches a transport.  The governed
 * HTTP facade owns the positive path and its evidence/ledger proof.</p>
 */
class McpClientCanonicalBoundaryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> COMMAND = List.of("mcp-server", "--stdio");
    private static final StableId ORG = new StableId("org-mcp-client");
    private static final StableId RUN = new StableId("run-mcp-client");
    private static final StableId NODE = new StableId("node-mcp-client");
    private static final StableId PROFILE = new StableId("profile-mcp-client");
    private static final StableId INSTANCE = new StableId("instance-mcp-client");
    private static final StableId EXECUTOR = new StableId("executor-mcp-client");
    private static final StableId ROUTE = new StableId("route-mcp-client");
    private static final StableId ASSIGNMENT = new StableId("assignment-mcp-client");
    private static final StableId POLICY_LEASE = new StableId("policy-lease-mcp-client");
    private static final StableId POLICY = new StableId("policy-mcp-client");
    private static final StableId DELEGATION = new StableId("delegation-mcp-client");
    private static final StableId POLICY_DECISION = new StableId("policy-decision-mcp-client");
    private static final StableId ACTION = new StableId("action-mcp-client");
    private static final StableId RESULT = new StableId("result-mcp-client");
    private static final Instant NOW = Instant.parse("2026-09-04T13:30:00Z");

    @Test
    void rawToolsCallIsRejectedBeforeTransport() {
        AtomicInteger sends = new AtomicInteger();
        McpClient client = new McpClient("mcp-boundary", new RecordingTransport(sends));
        ObjectNode params = MAPPER.createObjectNode().put("name", "write_file");

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> client.request("tools/call", params, 100));

        assertEquals("MCP_GOVERNANCE_CONTEXT_REQUIRED", failure.getMessage());
        assertEquals(0, sends.get(), "raw MCP tools/call must not touch the transport");
    }

    @Test
    void governedRequestRequiresTheCompleteCanonicalContextBeforeTransport() {
        AtomicInteger sends = new AtomicInteger();
        McpClient client = new McpClient("mcp-boundary", new RecordingTransport(sends));
        ObjectNode params = MAPPER.createObjectNode().put("name", "write_file");

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> client.requestGoverned("tools/call", params, 100, null, null));

        assertEquals("MCP_GOVERNANCE_CONTEXT_REQUIRED", failure.getMessage());
        assertEquals(0, sends.get(), "missing canonical context must not touch the transport");
    }

    @Test
    void rawControlRequestIsRejectedBeforeTransport() {
        for (String method : List.of("ping", "resources/list", "prompts/list", "logging/setLevel")) {
            AtomicInteger sends = new AtomicInteger();
            McpClient client = new McpClient("mcp-boundary", new RecordingTransport(sends));
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> client.request(method, null, 1));
            assertEquals("MCP_CONTROL_GOVERNANCE_CONTEXT_REQUIRED", failure.getMessage());
            assertEquals(0, sends.get(), "raw control must not touch the transport: " + method);
        }
    }

    @Test
    void legacyToolsListRequestRejectsBeforeTransport() {
        AtomicInteger sends = new AtomicInteger();
        McpClient client = new McpClient("mcp-boundary", new RecordingTransport(sends));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> client.request("tools/list", null, 100));

        assertEquals("MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED", failure.getMessage());
        assertEquals(0, sends.get(), "raw discovery must not touch the transport");
    }

    @Test
    void legacyConnectionsRejectBeforeStartingOrSending() {
        AtomicInteger starts = new AtomicInteger();
        McpClient client = new McpClient("mcp-boundary", new RecordingTransport(starts));

        IOException stdio = assertThrows(IOException.class,
                () -> client.connect(List.of("secret-server")));
        IOException http = assertThrows(IOException.class, client::connectHttp);

        assertEquals("MCP_STDIO_GOVERNANCE_CONTEXT_REQUIRED", stdio.getMessage());
        assertEquals("MCP_HTTP_GOVERNANCE_CONTEXT_REQUIRED", http.getMessage());
        assertEquals(0, starts.get(), "legacy connections must not touch a transport");
    }

    @Test
    void legacySessionLookupRejectsBeforeGlobalCacheReuse() {
        IOException failure = assertThrows(IOException.class,
                () -> McpClient.getOrCreateSession("mcp-boundary", COMMAND));

        assertEquals("MCP_SESSION_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
    }

    @Test
    void governedStdioHandshakeUsesCanonicalControlTransport() throws Exception {
        AtomicInteger claims = new AtomicInteger();
        HandshakeProcess process = new HandshakeProcess();
        McpStdioTransport transport = new McpStdioTransport(command -> {
            assertEquals(COMMAND, command);
            return process;
        });
        transport.configureCanonicalBoundary(new McpStdioTransport.CanonicalProcessStartBoundary() {
            @Override
            public StartClaim claim(McpStdioTransport.CanonicalProcessStartContext context,
                                    List<String> command) {
                claims.incrementAndGet();
                return StartClaim.accepted(this);
            }

            @Override
            public void started(StartClaim claim,
                                McpStdioTransport.CanonicalProcessStartContext context) {
            }

            @Override
            public void failed(StartClaim claim,
                               McpStdioTransport.CanonicalProcessStartContext context,
                               String reasonCode) {
            }
        });

        McpClient client = new McpClient("stdio-server", transport);
        try {
            client.connectGoverned(COMMAND, canonicalStartContext());
            assertEquals("2024-11-05", client.getNegotiatedProtocolVersion());
            assertEquals(1, claims.get());
            assertTrue(process.controlMessages.get() >= 2,
                    "initialize and initialized must use the governed control seam");
        } finally {
            transport.close();
        }
    }

    @Test
    void governedSessionCacheIsScopedToCanonicalRunAndIdentity() throws Exception {
        AtomicInteger claims = new AtomicInteger();
        HandshakeProcess firstProcess = new HandshakeProcess();
        HandshakeProcess secondProcess = new HandshakeProcess();
        McpStdioTransport firstTransport = new McpStdioTransport(command -> firstProcess);
        McpStdioTransport secondTransport = new McpStdioTransport(command -> secondProcess);
        McpStdioTransport.CanonicalProcessStartBoundary boundary = new RecordingBoundary(claims);
        try {
            McpClient first = McpClient.getOrCreateSession(
                    "stdio-server", COMMAND, SessionLifecycle.AGENT_LOOP,
                    canonicalStartContext(RUN, ACTION, "event-mcp-session-a"), boundary,
                    () -> new McpClient("stdio-server", firstTransport));
            McpClient sameScope = McpClient.getOrCreateSession(
                    "stdio-server", COMMAND, SessionLifecycle.AGENT_LOOP,
                    canonicalStartContext(RUN, ACTION, "event-mcp-session-a"), boundary,
                    () -> new McpClient("stdio-server", firstTransport));
            McpClient otherRun = McpClient.getOrCreateSession(
                    "stdio-server", COMMAND, SessionLifecycle.AGENT_LOOP,
                    canonicalStartContext(new StableId("run-mcp-client-other"),
                            new StableId("action-mcp-client-other"), "event-mcp-session-b"), boundary,
                    () -> new McpClient("stdio-server", secondTransport));

            assertSame(first, sameScope, "same canonical scope must reuse one session");
            assertNotSame(first, otherRun, "different Run scope must not share a session");
            assertEquals(2, claims.get(), "only one process start per canonical scope");

            otherRun.closeSession();
            sameScope.closeSession();
        } finally {
            firstTransport.close();
            secondTransport.close();
        }
    }

    @Test
    void registryLegacyMountRejectsBeforeClientLookup() {
        McpClientRegistry registry = new McpClientRegistry(false);

        registry.mountServer("legacy-server", COMMAND);

        assertEquals(McpClientRegistry.ConnectionState.FAILED,
                registry.getConnection("legacy-server").orElseThrow().state());
        assertThrows(RuntimeException.class, () -> registry.getClient("legacy-server"));
    }

    @Test
    void registryGovernedMountIsIdempotentAndRejectsCrossRunReuse() throws Exception {
        McpClientRegistry registry = new McpClientRegistry(false);
        AtomicInteger claims = new AtomicInteger();
        HandshakeProcess firstProcess = new HandshakeProcess();
        HandshakeProcess otherProcess = new HandshakeProcess();
        McpStdioTransport firstTransport = new McpStdioTransport(command -> firstProcess);
        McpStdioTransport otherTransport = new McpStdioTransport(command -> otherProcess);
        McpStdioTransport.CanonicalProcessStartBoundary boundary = new RecordingBoundary(claims);
        try {
            McpClientRegistry.McpConnection first = registry.mountServerGoverned(
                    "stdio-server", COMMAND, canonicalStartContext(), boundary,
                    () -> new McpClient("stdio-server", firstTransport));
            McpClientRegistry.McpConnection sameScope = registry.mountServerGoverned(
                    "stdio-server", COMMAND, canonicalStartContext(), boundary,
                    () -> new McpClient("stdio-server", firstTransport));
            McpClientRegistry.McpConnection otherRun = registry.mountServerGoverned(
                    "stdio-server", COMMAND,
                    canonicalStartContext(new StableId("run-mcp-client-other"),
                            new StableId("action-mcp-client-other"), "event-mcp-registry-b"), boundary,
                    () -> new McpClient("stdio-server", otherTransport));

            assertEquals(McpClientRegistry.ConnectionState.CONNECTED, first.state());
            assertEquals(McpClientRegistry.ConnectionState.CONNECTED, sameScope.state());
            assertEquals(McpClientRegistry.ConnectionState.FAILED, otherRun.state());
            assertEquals(1, claims.get(), "same canonical mount must claim one process");
            assertThrows(IllegalStateException.class,
                    () -> registry.getClient("stdio-server"),
                    "connected client handles remain inaccessible through the legacy projection");
        } finally {
            registry.unmountAll();
            firstTransport.close();
            otherTransport.close();
        }
    }

    @Test
    void legacyRegisterStdioRejectsBeforeClientLookup() {
        McpClientRegistry registry = new McpClientRegistry(false);
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                "legacy-server", "stdio", null, COMMAND, java.util.Map.of(), java.util.Map.of(),
                McpConfigManager.ConfigScope.PROJECT);

        McpClientRegistry.McpConnection connection = registry.register("legacy-server", config);

        assertEquals(McpClientRegistry.ConnectionState.FAILED, connection.state());
        assertThrows(RuntimeException.class, () -> registry.getClient("legacy-server"));
    }

    @Test
    void governedRegisterStdioProjectsOnlyAfterCanonicalHandshake() throws Exception {
        McpClientRegistry registry = new McpClientRegistry(false);
        HandshakeProcess process = new HandshakeProcess();
        McpStdioTransport transport = new McpStdioTransport(command -> process);
        AtomicInteger claims = new AtomicInteger();
        McpStdioTransport.CanonicalProcessStartBoundary boundary = new RecordingBoundary(claims);
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                "stdio-server", "stdio", null, COMMAND, java.util.Map.of(), java.util.Map.of(),
                McpConfigManager.ConfigScope.PROJECT);
        try {
            McpClientRegistry.McpConnection connection = registry.registerStdioGoverned(
                    "stdio-server", config, canonicalStartContext(), boundary,
                    () -> new McpClient("stdio-server", transport));

            assertEquals(McpClientRegistry.ConnectionState.CONNECTED, connection.state());
            assertEquals(1, claims.get());
            assertEquals("stdio-server", registry.getConnection("stdio-server").orElseThrow().serverName());
        } finally {
            registry.unmountAll();
            transport.close();
        }
    }

    @Test
    void legacyRegisterHttpRejectsBeforeNetwork() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        McpClientRegistry registry = new McpClientRegistry(false);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
            McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                    "http-server", "http", url, null, Map.of(), Map.of(),
                    McpConfigManager.ConfigScope.PROJECT);

            McpClientRegistry.McpConnection connection = registry.register("http-server", config);

            assertEquals(McpClientRegistry.ConnectionState.FAILED, connection.state());
            assertEquals(0, requests.get(), "legacy HTTP registration must not touch the endpoint");
            assertThrows(RuntimeException.class, () -> registry.getClient("http-server"));
        } finally {
            registry.unmountAll();
            server.stop(0);
        }
    }

    @Test
    void legacyMountHttpRejectsBeforeClientLookupOrNetwork() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        McpClientRegistry registry = new McpClientRegistry(false);
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        try {
            registry.mountHttpServer("legacy-mount", url,
                    Map.of("Authorization", "Bearer secret-not-used"));

            assertEquals(McpClientRegistry.ConnectionState.FAILED,
                    registry.getConnection("legacy-mount").orElseThrow().state());
            assertEquals(0, requests.get(), "legacy HTTP mount must not touch the endpoint");
            assertThrows(RuntimeException.class, () -> registry.getClient("legacy-mount"));
        } finally {
            registry.unmountAll();
            server.stop(0);
        }
    }

    @Test
    void governedRegisterHttpPerformsCanonicalHandshakeAndIsIdempotent() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger claims = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            requests.incrementAndGet();
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            ObjectNode response = MAPPER.createObjectNode().put("jsonrpc", "2.0");
            if (request.has("id")) {
                response.put("id", request.path("id").asText());
                ObjectNode result = MAPPER.createObjectNode();
                result.put("protocolVersion", "2024-11-05");
                result.set("serverInfo", MAPPER.createObjectNode()
                        .put("name", "http-fake-mcp").put("version", "1"));
                result.set("capabilities", MAPPER.createObjectNode());
                response.set("result", result);
            }
            byte[] body = response.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        McpClientRegistry registry = new McpClientRegistry(false);
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        McpHttpTransport transport = new McpHttpTransport(url, Map.of());
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                "http-server", "http", url, null, Map.of(), Map.of(),
                McpConfigManager.ConfigScope.PROJECT);
        McpHttpTransport.CanonicalHttpConnectionBoundary boundary =
                new RecordingHttpBoundary(claims);
        try {
            McpClientRegistry.McpConnection first = registry.registerHttpGoverned(
                    "http-server", config, canonicalHttpContext(url), boundary,
                    () -> new McpClient("http-server", transport));
            McpClientRegistry.McpConnection sameScope = registry.registerHttpGoverned(
                    "http-server", config, canonicalHttpContext(url), boundary,
                    () -> { throw new AssertionError("idempotent registration must not create a client"); });
            McpClientRegistry.McpConnection governedMount = registry.mountHttpServerGoverned(
                    "http-server", config, canonicalHttpContext(url), boundary,
                    () -> { throw new AssertionError("canonical mount must reuse the scoped client"); });

            assertEquals(McpClientRegistry.ConnectionState.CONNECTED, first.state());
            assertEquals(McpClientRegistry.ConnectionState.CONNECTED, sameScope.state());
            assertEquals(McpClientRegistry.ConnectionState.CONNECTED, governedMount.state());
            assertEquals(1, claims.get(), "one canonical scope must claim one HTTP connection");
            assertTrue(requests.get() >= 2, "initialize and initialized must use the local HTTP stub");
        } finally {
            registry.unmountAll();
            transport.close();
            server.stop(0);
        }
    }

    @Test
    void governedRegisterHttpRejectsEndpointDigestMismatchBeforeFactoryOrNetwork() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger factories = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        McpClientRegistry registry = new McpClientRegistry(false);
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                "http-server", "http", url, null, Map.of(), Map.of(),
                McpConfigManager.ConfigScope.PROJECT);
        try {
            McpClientRegistry.McpConnection connection = registry.registerHttpGoverned(
                    "http-server", config,
                    canonicalHttpContext(url + "/different-endpoint"),
                    new RecordingHttpBoundary(new AtomicInteger()),
                    () -> {
                        factories.incrementAndGet();
                        return new McpClient("http-server", new McpHttpTransport(url, Map.of()));
                    });

            assertEquals(McpClientRegistry.ConnectionState.FAILED, connection.state());
            assertEquals(0, factories.get());
            assertEquals(0, requests.get());
            assertThrows(RuntimeException.class, () -> registry.getClient("http-server"));
        } finally {
            registry.unmountAll();
            server.stop(0);
        }
    }

    private static McpHttpTransport.CanonicalHttpConnectionContext canonicalHttpContext(
            String endpoint) {
        String digest = McpHttpTransport.endpointDigest(endpoint);
        ActionEnvelope action = ActionEnvelope.forTool(
                ORG.value(), "workflow-mcp-http", RUN.value(), "trace-mcp-http",
                INSTANCE.value(), "parent-mcp-http", DELEGATION.value(), NODE.value(), 1,
                McpHttpTransport.HTTP_CONNECTION_TOOL_NAME, "connect", "mcp-http://http-server",
                McpHttpTransport.endpointParameters("http-server", digest), ACTION.value(),
                "idempotency-mcp-http", EXECUTOR.value(), POLICY_DECISION.value(), null);
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        ROUTE, ORG, RUN, NODE, PROFILE, INSTANCE, EXECUTOR, ASSIGNMENT,
                        POLICY_LEASE, POLICY, 1, new StableId("resource-mcp-http"), "rules-v1",
                        "trace-mcp-http", NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        ACTION, ORG, RUN, NODE, ROUTE, DELEGATION, POLICY_DECISION, null,
                        INSTANCE, "mcp.http.connect", "connect", action.actionDigest(),
                        "endpoint digest", NOW);
        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidence =
                new GovernedMcpHttpTransport.McpExecutionEvidenceContext(
                        route, actionFact, RESULT);
        return new McpHttpTransport.CanonicalHttpConnectionContext(
                action, GovernedExecutionToken.issue(action), "http-server",
                "event-mcp-http", digest, evidence);
    }

    private static final class RecordingHttpBoundary
            implements McpHttpTransport.CanonicalHttpConnectionBoundary {
        private final AtomicInteger claims;

        private RecordingHttpBoundary(AtomicInteger claims) {
            this.claims = claims;
        }

        @Override
        public ConnectionClaim claim(McpHttpTransport.CanonicalHttpConnectionContext context,
                                     String endpointDigest) {
            claims.incrementAndGet();
            return ConnectionClaim.accepted(this);
        }

        @Override
        public void started(ConnectionClaim claim,
                            McpHttpTransport.CanonicalHttpConnectionContext context) {
        }

        @Override
        public void failed(ConnectionClaim claim,
                           McpHttpTransport.CanonicalHttpConnectionContext context,
                           String reasonCode) {
        }
    }

    private static final class RecordingBoundary
            implements McpStdioTransport.CanonicalProcessStartBoundary {
        private final AtomicInteger claims;

        private RecordingBoundary(AtomicInteger claims) {
            this.claims = claims;
        }

        @Override
        public StartClaim claim(McpStdioTransport.CanonicalProcessStartContext context,
                                List<String> command) {
            claims.incrementAndGet();
            return StartClaim.accepted(this);
        }

        @Override
        public void started(StartClaim claim,
                            McpStdioTransport.CanonicalProcessStartContext context) {
        }

        @Override
        public void failed(StartClaim claim,
                           McpStdioTransport.CanonicalProcessStartContext context,
                           String reasonCode) {
        }
    }

    private static McpStdioTransport.CanonicalProcessStartContext canonicalStartContext() {
        return canonicalStartContext(RUN, ACTION, "event-mcp-client");
    }

    private static McpStdioTransport.CanonicalProcessStartContext canonicalStartContext(
            StableId runId, StableId actionId, String eventId) {
        ActionEnvelope action = ActionEnvelope.forTool(
                ORG.value(), "workflow-mcp-client", runId.value(), "trace-mcp-client",
                INSTANCE.value(), "parent-mcp-client", DELEGATION.value(), NODE.value(), 1,
                McpStdioTransport.PROCESS_TOOL_NAME, "execute", "mcp-stdio://stdio-server",
                McpStdioTransport.commandParameters(COMMAND), actionId.value(),
                "idempotency-mcp-client", EXECUTOR.value(), POLICY_DECISION.value(), null);
        AdapterExecutionEvidenceRepository.RouteFact route = new AdapterExecutionEvidenceRepository.RouteFact(
                ROUTE, ORG, runId, NODE, PROFILE, INSTANCE, EXECUTOR, ASSIGNMENT, POLICY_LEASE,
                POLICY, 1, new StableId("resource-mcp-client"), "rules-v1", "trace-mcp-client", NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        actionId, ORG, runId, NODE, ROUTE, DELEGATION, POLICY_DECISION, null,
                        INSTANCE, "mcp.process.start", "start", action.actionDigest(),
                        "stdio command fingerprint", NOW);
        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidence =
                new GovernedMcpHttpTransport.McpExecutionEvidenceContext(route, actionFact, RESULT);
        return new McpStdioTransport.CanonicalProcessStartContext(
                action, GovernedExecutionToken.issue(action), "stdio-server", eventId,
                McpStdioTransport.commandDigest(COMMAND), evidence);
    }

    private static final class RecordingTransport implements McpTransport {
        private final AtomicInteger sends;

        private RecordingTransport(AtomicInteger sends) {
            this.sends = sends;
        }

        @Override
        public void start(Consumer<String> onMessageReceived) {
        }

        @Override
        public void send(String jsonMessage) throws IOException {
            sends.incrementAndGet();
        }

        @Override
        public void close() {
        }
    }

    private static final class HandshakeProcess extends Process {
        private final PipedInputStream serverOutput;
        private final PipedOutputStream serverWriter;
        private final AtomicInteger controlMessages = new AtomicInteger();
        private final OutputStream clientInput;
        private volatile boolean alive = true;

        private HandshakeProcess() throws IOException {
            serverOutput = new PipedInputStream();
            serverWriter = new PipedOutputStream(serverOutput);
            clientInput = new OutputStream() {
                private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

                @Override
                public void write(int value) {
                    buffer.write(value);
                }

                @Override
                public void write(byte[] values, int offset, int length) {
                    buffer.write(values, offset, length);
                }

                @Override
                public void flush() throws IOException {
                    String raw = buffer.toString(StandardCharsets.UTF_8);
                    buffer.reset();
                    if (raw.isBlank()) return;
                    JsonNode request = MAPPER.readTree(raw.trim());
                    controlMessages.incrementAndGet();
                    if ("initialize".equals(request.path("method").asText())) {
                        ObjectNode result = MAPPER.createObjectNode();
                        result.put("protocolVersion", "2024-11-05");
                        ObjectNode serverInfo = MAPPER.createObjectNode();
                        serverInfo.put("name", "fake-mcp");
                        serverInfo.put("version", "1");
                        result.set("serverInfo", serverInfo);
                        result.set("capabilities", MAPPER.createObjectNode());
                        ObjectNode responseNode = MAPPER.createObjectNode();
                        responseNode.put("jsonrpc", "2.0");
                        responseNode.put("id", request.path("id").asText());
                        responseNode.set("result", result);
                        String response = responseNode.toString();
                        serverWriter.write((response + "\n").getBytes(StandardCharsets.UTF_8));
                        serverWriter.flush();
                    }
                }
            };
        }

        @Override public OutputStream getOutputStream() { return clientInput; }
        @Override public InputStream getInputStream() { return serverOutput; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { alive = false; return 0; }
        @Override public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) {
            alive = false;
            return true;
        }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() {
            alive = false;
            try { serverWriter.close(); } catch (IOException ignored) { }
            try { serverOutput.close(); } catch (IOException ignored) { }
        }
        @Override public Process destroyForcibly() { destroy(); return this; }
        @Override public boolean isAlive() { return alive; }
    }
}
