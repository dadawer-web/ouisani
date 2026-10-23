package com.ouisani.aios.core.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.syscall.SyscallDispatcher;
import com.ouisani.aios.core.syscall.SyscallRequest;
import com.ouisani.aios.core.syscall.SyscallResponse;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.DynamicMcpTool;
import com.ouisani.aios.core.tool.McpToolBridge;
import com.ouisani.aios.core.tool.McpTool;
import com.ouisani.aios.core.tool.ToolRegistry;
import com.ouisani.aios.core.tool.ToolOutput;
import com.ouisani.aios.core.mcp.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline tests for the single MCP HTTP tools/call leaf migrated to the
 * durable Action Ledger.  The loopback server is only a deterministic remote
 * endpoint substitute; it is not a production MCP provider.
 */
class GovernedMcpHttpTransportTest {

    private static final Instant NOW = Instant.parse("2026-08-25T05:00:00Z");
    private static final StableId ORG = new StableId("org-governed-mcp");
    private static final StableId RUN = new StableId("run-governed-mcp");
    private static final StableId NODE = new StableId("node-governed-mcp");
    private static final StableId PARENT = new StableId("instance-governed-mcp-parent");
    private static final StableId CHILD = new StableId("instance-governed-mcp-child");
    private static final StableId LEAF = new StableId("instance-governed-mcp-leaf");
    private static final StableId DELEGATION = new StableId("delegation-governed-mcp-child");
    private static final StableId ROUTE = new StableId("route-governed-mcp");
    private static final StableId ACTION = new StableId("action-governed-mcp");
    private static final StableId POLICY_DECISION = new StableId("policy-decision-governed-mcp");
    private static final StableId RESULT = new StableId("result-governed-mcp");
    private static final StableId SPACE = new StableId("space-governed-mcp");
    private static final StableId EXECUTOR = new StableId("executor-governed-mcp");
    private static final String MESSAGE = "{\"jsonrpc\":\"2.0\",\"id\":\"mcp-1\","
            + "\"method\":\"tools/call\",\"params\":{\"name\":\"safe_tool\","
            + "\"arguments\":{\"value\":\"safe\"}}}";

    @TempDir
    Path tempDir;

    private HttpServer server;
    private AtomicInteger postRequests;
    private SqliteConnectionFactory database;
    private DelegationLeaseService delegations;
    private ActionLedgerRepository ledger;
    private AdapterExecutionEvidenceRepository evidence;
    private McpHttpTransport transport;
    private GovernedMcpHttpTransport governed;
    private ActionEnvelope envelope;
    private DelegationLeaseService.ActionContext delegationContext;
    private GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext;

    @BeforeEach
    void setUp() throws Exception {
        postRequests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", new StubHandler());
        server.createContext("/mcp/sse", new NotFoundHandler());
        server.start();

        database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("control-plane.sqlite")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedControlPlaneFacts();

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        delegations = new DelegationLeaseService(database, clock);
        DelegationResourceScope scope = scope("mcp:server");
        DelegationLeaseService.ServiceResult<?> root = delegations.issueRoot(
                new DelegationLeaseService.RootRequest(
                        new StableId("delegation-governed-mcp-root"), ORG, RUN, null, PARENT, CHILD,
                        Set.of("mcp.call"), scope, DelegationBudget.of(3),
                        NOW.minusSeconds(1), NOW.plusSeconds(600), "mcp leaf test root"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, root.outcome(), root.reasonCode());
        DelegationLeaseService.ServiceResult<?> child = delegations.issueChild(
                new DelegationLeaseService.ChildRequest(
                        DELEGATION, ORG, RUN, new StableId("delegation-governed-mcp-root"),
                        CHILD, LEAF, Set.of("mcp.call"), scope, DelegationBudget.of(1),
                        NOW.minusSeconds(1), NOW.plusSeconds(300), "mcp leaf test child"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, child.outcome(), child.reasonCode());

        delegationContext = new DelegationLeaseService.ActionContext(
                ORG, RUN, LEAF, DELEGATION, "mcp.call", scope);
        transport = new McpHttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp",
                java.util.Map.of("Authorization", "Bearer secret-not-logged"));
        transport.start(message -> { });

        GovernedMcpHttpTransport.McpMessageInput input =
                new GovernedMcpHttpTransport.McpMessageInput(MESSAGE);
        envelope = ActionEnvelope.forTool(ORG.value(), "workflow-governed-mcp", RUN.value(),
                "trace-governed-mcp", LEAF.value(), CHILD.value(), DELEGATION.value(),
                NODE.value(), 1, GovernedMcpHttpTransport.TOOL_NAME, "execute",
                "mcp://server/safe_tool", input.toJson(), ACTION.value(),
                "idempotency-governed-mcp", EXECUTOR.value(), POLICY_DECISION.value(), null);
        evidenceContext = evidenceContext(envelope);
        ledger = new ActionLedgerRepository(database);
        governed = new GovernedMcpHttpTransport(transport, ActionGate.instance(),
                delegations, ledger, evidence);
    }

    @AfterEach
    void tearDown() {
        SyscallDispatcher.getInstance().configureGovernedMcpTransports(java.util.Map.of());
        if (transport != null) transport.close();
        if (server != null) server.stop(0);
    }

    @Test
    void legacyToolsCallIsFailClosedBeforeHttpPost() throws Exception {
        McpHttpTransport legacy = new McpHttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", java.util.Map.of());
        legacy.start(message -> { });
        try {
            IOException failure = assertThrows(IOException.class, () -> legacy.send(MESSAGE));
            assertTrue(failure.getMessage().contains("governance"));
            assertEquals(0, postRequests.get());
        } finally {
            legacy.close();
        }
    }

    @Test
    void legacyMcpToolCallerWithoutCanonicalContextIsFailClosed() {
        McpTool legacy = new McpTool();
        ToolOutput result = legacy.call(
                new McpTool.Input("server", "safe_tool", "{\"value\":\"safe\"}"),
                new ToolContext(LEAF.value(), null, "/work"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("MCP_GOVERNANCE_CONTEXT_REQUIRED"));
        assertEquals(0, postRequests.get());
    }

    @Test
    void injectedMcpToolCallerUsesGovernedFacadeAndReverseLookupIsComplete() {
        McpTool.Input callerInput =
                new McpTool.Input("server", "safe_tool", "{\"value\":\"safe\"}");
        String message = McpTool.toJsonRpcMessage(callerInput, ACTION.value());
        GovernedMcpHttpTransport.McpMessageInput transportInput =
                new GovernedMcpHttpTransport.McpMessageInput(message);
        ActionEnvelope callerEnvelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-governed-mcp-caller", RUN.value(),
                "trace-governed-mcp-caller", LEAF.value(), CHILD.value(), DELEGATION.value(),
                NODE.value(), 1, GovernedMcpHttpTransport.TOOL_NAME, "execute",
                "mcp://server/safe_tool", transportInput.toJson(), ACTION.value(),
                "idempotency-governed-mcp-caller", EXECUTOR.value(), POLICY_DECISION.value(), null);
        GovernedMcpHttpTransport.McpExecutionEvidenceContext callerEvidence =
                evidenceContext(callerEnvelope);
        ToolContext callerContext = new ToolContext(LEAF.value(), null, "/work")
                .withMcpExecutionContext(new McpToolExecutionContext(
                        callerEnvelope, allowingChecker(), delegationContext, callerEvidence));
        McpTool caller = new McpTool(java.util.Map.of("server", governed));

        ToolOutput first = caller.call(callerInput, callerContext);
        ToolOutput duplicate = caller.call(callerInput, callerContext);

        assertTrue(first.success(), first.toText());
        assertTrue(duplicate.success(), duplicate.toText());
        assertEquals(1, postRequests.get(), "McpTool caller must use one durable action");
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    @Test
    void injectedMcpToolCallerWithoutFixedServerBindingDoesNotUseRegistryFallback() {
        McpTool.Input callerInput =
                new McpTool.Input("server", "safe_tool", "{\"value\":\"safe\"}");
        String message = McpTool.toJsonRpcMessage(callerInput, ACTION.value());
        GovernedMcpHttpTransport.McpMessageInput transportInput =
                new GovernedMcpHttpTransport.McpMessageInput(message);
        ActionEnvelope callerEnvelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-governed-mcp-unbound", RUN.value(),
                "trace-governed-mcp-unbound", LEAF.value(), CHILD.value(), DELEGATION.value(),
                NODE.value(), 1, GovernedMcpHttpTransport.TOOL_NAME, "execute",
                "mcp://server/safe_tool", transportInput.toJson(), ACTION.value(),
                "idempotency-governed-mcp-unbound", EXECUTOR.value(), POLICY_DECISION.value(), null);
        ToolContext callerContext = new ToolContext(LEAF.value(), null, "/work")
                .withMcpExecutionContext(new McpToolExecutionContext(
                        callerEnvelope, allowingChecker(), delegationContext,
                        evidenceContext(callerEnvelope)));

        ToolOutput result = new McpTool().call(callerInput, callerContext);

        assertFalse(result.success());
        assertTrue(result.toText().contains("MCP_GOVERNED_SERVER_NOT_BOUND"));
        assertEquals(0, postRequests.get());
    }

    @Test
    void legacySyscallMcpCallerWithoutCanonicalContextIsFailClosed() {
        SyscallDispatcher dispatcher = SyscallDispatcher.getInstance();
        dispatcher.configureGovernedMcpTransports(java.util.Map.of("server", governed));

        SyscallResponse result = dispatcher.execute(LEAF.value(),
                new SyscallRequest("tool", "call",
                        new com.ouisani.aios.core.syscall.schema.ToolPayload(
                                "mcp.server.safe_tool", java.util.Map.of("value", "safe"))));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains(
                "MCP_SYSCALL_GOVERNANCE_CONTEXT_REQUIRED"));
        assertEquals(0, postRequests.get(), "缺少 canonical context 不得触达 MCP");
    }

    @Test
    void injectedSyscallMcpCallerUsesGovernedFacadeAndReverseLookupIsComplete() {
        SyscallDispatcher dispatcher = SyscallDispatcher.getInstance();
        dispatcher.configureGovernedMcpTransports(java.util.Map.of("server", governed));
        McpToolExecutionContext canonical = syscallExecutionContext(
                "workflow-governed-syscall-mcp", "trace-governed-syscall-mcp",
                "idempotency-governed-syscall-mcp");
        SyscallRequest request = new SyscallRequest("tool", "call",
                new com.ouisani.aios.core.syscall.schema.ToolPayload(
                        "mcp.server.safe_tool", java.util.Map.of("value", "safe")));

        SyscallResponse first = dispatcher.execute(LEAF.value(), request, canonical);
        SyscallResponse duplicate = dispatcher.execute(LEAF.value(), request, canonical);

        assertTrue(first.success(), first.toString());
        assertTrue(duplicate.success(), duplicate.toString());
        assertEquals(1, postRequests.get(), "Syscall MCP caller must use one durable action");
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(LEAF, reverse.action().agentInstanceId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    @Test
    void injectedSyscallMcpCallerWithoutFixedServerBindingDoesNotUseRegistryFallback() {
        SyscallDispatcher dispatcher = SyscallDispatcher.getInstance();
        dispatcher.configureGovernedMcpTransports(java.util.Map.of());
        SyscallRequest request = new SyscallRequest("tool", "call",
                new com.ouisani.aios.core.syscall.schema.ToolPayload(
                        "mcp.server.safe_tool", java.util.Map.of("value", "safe")));

        SyscallResponse result = dispatcher.execute(LEAF.value(), request,
                syscallExecutionContext("workflow-governed-syscall-unbound",
                        "trace-governed-syscall-unbound",
                        "idempotency-governed-syscall-unbound"));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains(
                "MCP_SYSCALL_GOVERNED_SERVER_NOT_BOUND"));
        assertEquals(0, postRequests.get(), "未绑定固定 facade 不得回退 Registry");
    }

    @Test
    void injectedSyscallMcpCallerIdentityMismatchIsDeniedBeforeMcpPost() {
        SyscallDispatcher dispatcher = SyscallDispatcher.getInstance();
        dispatcher.configureGovernedMcpTransports(java.util.Map.of("server", governed));
        SyscallRequest request = new SyscallRequest("tool", "call",
                new com.ouisani.aios.core.syscall.schema.ToolPayload(
                        "mcp.server.safe_tool", java.util.Map.of("value", "safe")));

        SyscallResponse result = dispatcher.execute("spoofed-agent", request,
                syscallExecutionContext("workflow-governed-syscall-spoof",
                        "trace-governed-syscall-spoof",
                        "idempotency-governed-syscall-spoof"));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains(
                "MCP_SYSCALL_GOVERNED_CALL_REJECTED:mcp_identity_missing_or_mismatched"));
        assertEquals(0, postRequests.get(), "伪造身份不得触达 MCP");
    }

    @Test
    void legacyDynamicMcpToolCallerWithoutCanonicalContextIsFailClosed() {
        DynamicMcpTool legacy = new DynamicMcpTool(
                "server", "safe_tool", "safe tool", "{}");
        ToolOutput result = legacy.call(
                new DynamicMcpTool.Input("{\"value\":\"safe\"}"),
                new ToolContext(LEAF.value(), null, "/work"));

        assertFalse(result.success());
        assertTrue(result.toText().contains("MCP_DYNAMIC_GOVERNANCE_CONTEXT_REQUIRED"));
        assertEquals(0, postRequests.get());
    }

    @Test
    void injectedDynamicMcpToolCallerUsesGovernedFacadeAndReverseLookupIsComplete() {
        DynamicMcpTool.Input callerInput =
                new DynamicMcpTool.Input("{\"value\":\"safe\"}");
        String message = McpTool.toJsonRpcMessage(
                new McpTool.Input("server", "safe_tool", callerInput.arguments()), ACTION.value());
        GovernedMcpHttpTransport.McpMessageInput transportInput =
                new GovernedMcpHttpTransport.McpMessageInput(message);
        ActionEnvelope callerEnvelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-governed-dynamic-mcp-caller", RUN.value(),
                "trace-governed-dynamic-mcp-caller", LEAF.value(), CHILD.value(), DELEGATION.value(),
                NODE.value(), 1, GovernedMcpHttpTransport.TOOL_NAME, "execute",
                "mcp://server/safe_tool", transportInput.toJson(), ACTION.value(),
                "idempotency-governed-dynamic-mcp-caller", EXECUTOR.value(),
                POLICY_DECISION.value(), null);
        GovernedMcpHttpTransport.McpExecutionEvidenceContext callerEvidence =
                evidenceContext(callerEnvelope);
        ToolContext callerContext = new ToolContext(LEAF.value(), null, "/work")
                .withMcpExecutionContext(new McpToolExecutionContext(
                        callerEnvelope, allowingChecker(), delegationContext, callerEvidence));
        DynamicMcpTool caller = new DynamicMcpTool(
                "server", "safe_tool", "safe tool", "{}", governed);

        ToolOutput first = caller.call(callerInput, callerContext);
        ToolOutput duplicate = caller.call(callerInput, callerContext);

        assertTrue(first.success(), first.toText());
        assertTrue(duplicate.success(), duplicate.toText());
        assertEquals(1, postRequests.get(), "DynamicMcpTool caller must use one durable action");
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    @Test
    void injectedDynamicMcpToolCallerWithoutFixedTransportDoesNotUseRegistryFallback() {
        DynamicMcpTool.Input callerInput =
                new DynamicMcpTool.Input("{\"value\":\"safe\"}");
        String message = McpTool.toJsonRpcMessage(
                new McpTool.Input("server", "safe_tool", callerInput.arguments()), ACTION.value());
        GovernedMcpHttpTransport.McpMessageInput transportInput =
                new GovernedMcpHttpTransport.McpMessageInput(message);
        ActionEnvelope callerEnvelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-governed-dynamic-mcp-unbound", RUN.value(),
                "trace-governed-dynamic-mcp-unbound", LEAF.value(), CHILD.value(), DELEGATION.value(),
                NODE.value(), 1, GovernedMcpHttpTransport.TOOL_NAME, "execute",
                "mcp://server/safe_tool", transportInput.toJson(), ACTION.value(),
                "idempotency-governed-dynamic-mcp-unbound", EXECUTOR.value(),
                POLICY_DECISION.value(), null);
        ToolContext callerContext = new ToolContext(LEAF.value(), null, "/work")
                .withMcpExecutionContext(new McpToolExecutionContext(
                        callerEnvelope, allowingChecker(), delegationContext,
                        evidenceContext(callerEnvelope)));

        DynamicMcpTool result = new DynamicMcpTool(
                "server", "safe_tool", "safe tool", "{}", null);
        ToolOutput output = result.call(callerInput, callerContext);

        assertFalse(output.success());
        assertTrue(output.toText().contains("MCP_DYNAMIC_GOVERNED_TRANSPORT_NOT_BOUND"));
        assertEquals(0, postRequests.get());
    }

    @Test
    void legacyToolBridgeDoesNotReadRegistryBeforeFixedBinding() {
        McpClientRegistry registry = new McpClientRegistry(false) {
            @Override
            public boolean hasServer(String serverName) {
                throw new AssertionError("unbound bridge must not inspect the registry");
            }
        };
        McpToolBridge bridge = new McpToolBridge(registry, ToolRegistry.instance());
        bridge.configureGovernedTransports(Map.of());

        assertEquals(0, bridge.discoverAndRegister("bridge-unbound-server"));
    }

    @Test
    void dynamicToolProjectionIsScopedAndRemovedWhenConnectionStops() {
        McpClientRegistry registry = new McpClientRegistry(false);
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                "bridge-lifecycle-server", "http", "http://127.0.0.1:9/mcp", null,
                Map.of(), Map.of(), McpConfigManager.ConfigScope.PROJECT);
        McpClientRegistry.McpConnection connection = registry.register(
                "bridge-lifecycle-server", config);
        connection.setState(McpClientRegistry.ConnectionState.CONNECTED);
        connection.addTool(new McpClientRegistry.McpToolDef(
                "safe_tool", "safe", "{}", "bridge-lifecycle-server", null, null));

        McpToolBridge bridge = new McpToolBridge(registry, ToolRegistry.instance());
        String projectedName = "mcp__bridge-lifecycle-server__safe_tool";
        try {
            bridge.configureGovernedTransports(Map.of("bridge-lifecycle-server", governed));
            assertEquals(1, bridge.discoverAndRegister("bridge-lifecycle-server"));
            assertTrue(ToolRegistry.instance().get(projectedName).isPresent());
            assertEquals(Set.of(projectedName), bridge.getRegisteredToolNames(
                    "bridge-lifecycle-server"));

            connection.setState(McpClientRegistry.ConnectionState.DISCONNECTED);
            assertEquals(0, bridge.discoverAndRegister("bridge-lifecycle-server"));
            assertTrue(ToolRegistry.instance().get(projectedName).isEmpty(),
                    "disconnected MCP tools must not remain executable in the compatibility catalog");
            assertTrue(bridge.getRegisteredToolNames("bridge-lifecycle-server").isEmpty());
        } finally {
            bridge.configureGovernedTransports(Map.of());
            registry.disconnectAll();
            ToolRegistry.instance().unregister(projectedName);
        }
    }

    @Test
    void staleProjectionCannotRemoveAReplacedToolWithTheSameName() {
        McpClientRegistry registry = new McpClientRegistry(false);
        McpConfigManager.McpServerConfig config = new McpConfigManager.McpServerConfig(
                "bridge-collision-server", "http", "http://127.0.0.1:9/mcp", null,
                Map.of(), Map.of(), McpConfigManager.ConfigScope.PROJECT);
        McpClientRegistry.McpConnection connection = registry.register(
                "bridge-collision-server", config);
        connection.setState(McpClientRegistry.ConnectionState.CONNECTED);
        connection.addTool(new McpClientRegistry.McpToolDef(
                "safe_tool", "safe", "{}", "bridge-collision-server", null, null));

        McpToolBridge bridge = new McpToolBridge(registry, ToolRegistry.instance());
        String projectedName = "mcp__bridge-collision-server__safe_tool";
        DynamicMcpTool replacement = new DynamicMcpTool(
                "bridge-collision-server", "safe_tool", "replacement", "{}");
        try {
            bridge.configureGovernedTransports(Map.of("bridge-collision-server", governed));
            assertEquals(1, bridge.discoverAndRegister("bridge-collision-server"));
            ToolRegistry.instance().register(replacement);

            assertEquals(1, bridge.unregisterServer("bridge-collision-server"));
            assertSame(replacement, ToolRegistry.instance().get(projectedName).orElseThrow(),
                    "stale projection cleanup must not remove a newer catalog entry");
        } finally {
            bridge.configureGovernedTransports(Map.of());
            registry.disconnectAll();
            ToolRegistry.instance().unregister(projectedName);
        }
    }

    @Test
    void legacyMcpClientRegistryCallerWithoutCanonicalContextIsFailClosed() {
        McpClientRegistry registry = new McpClientRegistry(false);
        registry.configureGovernedMcpCallBindings(Map.of("server", governed));

        Object result = registry.callTool("server", "safe_tool",
                Map.of("value", "safe"));

        assertEquals("MCP_GOVERNANCE_CONTEXT_REQUIRED", ((Map<?, ?>) result).get("error"));
        assertEquals(0, postRequests.get(), "旧三参数入口不得触达 MCP");
    }

    @Test
    void mcpClientRegistryUsesFixedClientThroughGovernanceAndEvidenceLedger() throws Exception {
        AtomicInteger clientCalls = new AtomicInteger();
        JsonNode clientResponse = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}" );
        McpClient fixedClient = new McpClient("server") {
            @Override
            public JsonNode requestGoverned(String method, JsonNode params, long timeoutMs,
                                            GovernedExecutionToken token,
                                            McpToolExecutionContext executionContext) {
                assertEquals("tools/call", method);
                assertTrue(params != null && params.path("name").isTextual());
                clientCalls.incrementAndGet();
                return clientResponse;
            }
        };
        GovernedMcpHttpTransport clientFacade = new GovernedMcpHttpTransport(
                fixedClient, ActionGate.instance(), delegations, ledger, evidence);
        McpClientRegistry registry = new McpClientRegistry(false);
        registry.configureGovernedMcpCallBindings(Map.of("server", clientFacade));

        McpToolExecutionContext context = syscallExecutionContext(
                "workflow-governed-registry-client", "trace-governed-registry-client",
                "idempotency-governed-registry-client");
        Object first = registry.callTool("server", "safe_tool", Map.of("value", "safe"), context);
        Object duplicate = registry.callTool("server", "safe_tool", Map.of("value", "safe"), context);

        assertTrue(first.toString().contains("content"), "应返回固定客户端的结构化结果");
        assertEquals("replayed", ((Map<?, ?>) duplicate).get("status"));
        assertEquals(1, clientCalls.get(), "同一 action 只能调用一次固定 MCP 客户端");
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
        assertEquals(0, postRequests.get(), "本测试的真实执行器是固定 McpClient 替身，不是 HTTP stub");
    }

    @Test
    void mcpClientRegistryRejectsUnboundServerAndCrossServerCanonicalTarget() {
        McpClientRegistry registry = new McpClientRegistry(false);
        McpToolExecutionContext context = syscallExecutionContext(
                "workflow-governed-registry-unbound", "trace-governed-registry-unbound",
                "idempotency-governed-registry-unbound");

        Object unbound = registry.callTool("server", "safe_tool", Map.of("value", "safe"), context);
        assertEquals("MCP_GOVERNED_SERVER_NOT_BOUND", ((Map<?, ?>) unbound).get("error"));

        registry.configureGovernedMcpCallBindings(Map.of("other-server", governed));
        Object wrongTarget = registry.callTool("other-server", "safe_tool",
                Map.of("value", "safe"), context);
        assertEquals("MCP_CANONICAL_TARGET_MISMATCH", ((Map<?, ?>) wrongTarget).get("error"));
        assertEquals(0, postRequests.get(), "未绑定/跨 server 目标不得触达 MCP");
    }

    @Test
    void mcpClientRegistryRejectsChangedArgumentsBeforeTransport() {
        McpClientRegistry registry = new McpClientRegistry(false);
        registry.configureGovernedMcpCallBindings(Map.of("server", governed));
        McpToolExecutionContext context = syscallExecutionContext(
                "workflow-governed-registry-digest", "trace-governed-registry-digest",
                "idempotency-governed-registry-digest");

        Object result = registry.callTool("server", "safe_tool",
                Map.of("value", "changed"), context);

        assertEquals("MCP_GOVERNED_CALL_REJECTED:action_digest_invalid",
                ((Map<?, ?>) result).get("error"));
        assertEquals(0, postRequests.get(), "参数 digest 变化不得触达 MCP");
    }

    @Test
    void mcpClientRegistryRejectsCanonicalTargetForDifferentTool() {
        McpClientRegistry registry = new McpClientRegistry(false);
        registry.configureGovernedMcpCallBindings(Map.of("server", governed));
        McpToolExecutionContext context = syscallExecutionContext(
                "workflow-governed-registry-tool", "trace-governed-registry-tool",
                "idempotency-governed-registry-tool");

        Object result = registry.callTool("server", "different_tool",
                Map.of("value", "safe"), context);

        assertEquals("MCP_CANONICAL_TARGET_MISMATCH", ((Map<?, ?>) result).get("error"));
        assertEquals(0, postRequests.get(), "跨 tool 目标不得触达 MCP");
    }

    @Test
    void missingDelegationOrEvidenceIsDeniedBeforeMcpPost() {
        GovernedMcpHttpTransport.ExecutionResult missingDelegation = governed.execute(
                envelope, MESSAGE, new ToolContext(LEAF.value(), null, "/work"),
                allowingChecker(), null, evidenceContext);
        GovernedMcpHttpTransport.ExecutionResult missingEvidence = governed.execute(
                envelope, MESSAGE, new ToolContext(LEAF.value(), null, "/work"),
                allowingChecker(), delegationContext, null);

        assertEquals("delegation_context_missing", missingDelegation.reasonCode());
        assertEquals("evidence_context_missing_or_mismatched", missingEvidence.reasonCode());
        assertEquals(0, postRequests.get());
    }

    @Test
    void governedCallPersistsLineageAndDuplicateIsOneHttpPost() {
        GovernedMcpHttpTransport.ExecutionResult first = execute(MESSAGE, allowingChecker());
        GovernedMcpHttpTransport.ExecutionResult duplicate = execute(MESSAGE, allowingChecker());

        assertTrue(first.success(), first.reasonCode());
        assertTrue(duplicate.success(), duplicate.reasonCode());
        assertTrue(duplicate.duplicate());
        assertEquals(1, postRequests.get(), "同一 MCP action 只允许一次 HTTP 副作用");
        assertTrue(evidence.actionExists(ORG, RUN, ACTION));
        assertEquals("SUCCEEDED", evidence.findResult(ORG, RUN, RESULT).orElseThrow().resultStatus());

        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(LEAF, reverse.action().agentInstanceId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
    }

    @Test
    void completedMcpCallReplaysAfterRestartWithoutMcpPost() {
        GovernedMcpHttpTransport.ExecutionResult first = execute(MESSAGE, allowingChecker());
        assertTrue(first.success(), first.reasonCode());
        transport.close();

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        McpHttpTransport restartedTransport = new McpHttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", java.util.Map.of());
        GovernedMcpHttpTransport restarted = new GovernedMcpHttpTransport(
                restartedTransport, ActionGate.instance(), delegations, restartedLedger, evidence);
        GovernedMcpHttpTransport.ExecutionResult replay = restarted.execute(
                envelope, MESSAGE, new ToolContext(LEAF.value(), null, "/work"),
                allowingChecker(), delegationContext, evidenceContext);

        assertTrue(replay.success(), replay.reasonCode());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, postRequests.get(), "跨重启 replay 不得再次发送 MCP POST");
        assertEquals(ActionLedgerState.COMPLETED,
                restartedLedger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    @Test
    void executingMcpClaimBecomesInDoubtAfterRestartAndNeverPosts() {
        ActionLedgerRepository.ClaimResult claimed = ledger.claim(
                new ActionLedgerRepository.ClaimCommand(
                        envelope.actionId(), envelope.idempotencyKey(), envelope.actionDigest(),
                        ORG, RUN, NODE, LEAF, EXECUTOR, DELEGATION, POLICY_DECISION, null,
                        GovernedMcpHttpTransport.TOOL_NAME, GovernedMcpHttpTransport.TOOL_NAME,
                        envelope.target(), 1, NOW));
        assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        McpHttpTransport restartedTransport = new McpHttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", java.util.Map.of());
        GovernedMcpHttpTransport restarted = new GovernedMcpHttpTransport(
                restartedTransport, ActionGate.instance(), delegations, restartedLedger, evidence);
        GovernedMcpHttpTransport.ExecutionResult result = restarted.execute(
                envelope, MESSAGE, new ToolContext(LEAF.value(), null, "/work"),
                allowingChecker(), delegationContext, evidenceContext);

        assertFalse(result.success());
        assertEquals("action_in_doubt", result.reasonCode());
        assertEquals(0, postRequests.get());
        assertEquals(ActionLedgerState.IN_DOUBT,
                restartedLedger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    @Test
    void changedMcpMessageUnderSameActionIdentityIsRejected() {
        GovernedMcpHttpTransport.ExecutionResult changed = execute(
                MESSAGE.replace("safe_tool", "different_tool"), allowingChecker());

        assertFalse(changed.success());
        assertEquals("mcp_target_tool_mismatch", changed.reasonCode());
        assertEquals(0, postRequests.get());
    }

    @Test
    void policyDenialIsRecordedAndNeverReachesMcp() {
        GovernedMcpHttpTransport.ExecutionResult denied = execute(MESSAGE, denyingChecker());

        assertFalse(denied.success());
        assertFalse(denied.executed());
        assertEquals(0, postRequests.get());
        assertEquals("REJECTED", evidence.findResult(ORG, RUN, RESULT).orElseThrow().resultStatus());
    }

    @Test
    void durableHttpConnectionBoundaryWritesReverseEvidence() {
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        String endpointDigest = McpHttpTransport.endpointDigest(endpoint);
        StableId connectionActionId = new StableId("action-governed-mcp-connect");
        StableId connectionResultId = new StableId("result-governed-mcp-connect");
        ActionEnvelope connectionAction = ActionEnvelope.forTool(
                ORG.value(), "workflow-governed-mcp", RUN.value(), "trace-governed-mcp-connect",
                LEAF.value(), CHILD.value(), DELEGATION.value(), NODE.value(), 1,
                McpHttpTransport.HTTP_CONNECTION_TOOL_NAME, "connect", "mcp-http://server",
                McpHttpTransport.endpointParameters("server", endpointDigest),
                connectionActionId.value(), "idempotency-governed-mcp-connect",
                EXECUTOR.value(), POLICY_DECISION.value(), null);
        AdapterExecutionEvidenceRepository.ActionFact connectionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        connectionActionId, ORG, RUN, NODE, ROUTE, DELEGATION,
                        POLICY_DECISION, null, LEAF, "mcp.http.connect", "connect",
                        connectionAction.actionDigest(), "endpoint digest", NOW);
        McpHttpTransport.CanonicalHttpConnectionContext context =
                new McpHttpTransport.CanonicalHttpConnectionContext(
                        connectionAction, GovernedExecutionToken.issue(connectionAction),
                        "server", "event-governed-mcp-connect", endpointDigest,
                        new GovernedMcpHttpTransport.McpExecutionEvidenceContext(
                                evidenceContext.route(), connectionFact, connectionResultId));
        DurableMcpHttpConnectionBoundary boundary =
                new DurableMcpHttpConnectionBoundary(ledger, evidence,
                        Clock.fixed(NOW, ZoneOffset.UTC));

        McpHttpTransport.CanonicalHttpConnectionBoundary.ConnectionClaim claim =
                boundary.claim(context, endpointDigest);

        assertEquals("CLAIMED", claim.reasonCode());
        boundary.started(claim, context);
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, connectionActionId.value()).orElseThrow().state());
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, connectionActionId).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(connectionActionId, reverse.result().actionId());
        assertEquals(connectionResultId, reverse.result().resultId());
    }

    private GovernedMcpHttpTransport.ExecutionResult execute(String message,
                                                               PermissionChecker checker) {
        return governed.execute(envelope, message, new ToolContext(LEAF.value(), null, "/work"),
                checker, delegationContext, evidenceContext);
    }

    private McpToolExecutionContext syscallExecutionContext(String workflowId,
                                                              String traceId,
                                                              String idempotencyKey) {
        McpTool.Input callerInput =
                new McpTool.Input("server", "safe_tool", "{\"value\":\"safe\"}");
        String message = McpTool.toJsonRpcMessage(callerInput, ACTION.value());
        GovernedMcpHttpTransport.McpMessageInput transportInput =
                new GovernedMcpHttpTransport.McpMessageInput(message);
        ActionEnvelope callerEnvelope = ActionEnvelope.forTool(
                ORG.value(), workflowId, RUN.value(), traceId, LEAF.value(), CHILD.value(),
                DELEGATION.value(), NODE.value(), 1, GovernedMcpHttpTransport.TOOL_NAME,
                "execute", "mcp://server/safe_tool", transportInput.toJson(), ACTION.value(),
                idempotencyKey, EXECUTOR.value(), POLICY_DECISION.value(), null);
        return new McpToolExecutionContext(callerEnvelope, allowingChecker(), delegationContext,
                evidenceContext(callerEnvelope));
    }

    private PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("test policy allow", "test");
            }
        };
    }

    private PermissionChecker denyingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.deny("test policy deny", "test");
            }
        };
    }

    private GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext(
            ActionEnvelope actionEnvelope) {
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        ROUTE, ORG, RUN, NODE, new StableId("profile-governed-mcp"), LEAF,
                        EXECUTOR, new StableId("assignment-lease-governed-mcp"),
                        new StableId("policy-lease-governed-mcp"),
                        new StableId("policy-governed-mcp"), 1, SPACE, "policy.v1",
                        actionEnvelope.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact action =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        ACTION, ORG, RUN, NODE, ROUTE, DELEGATION,
                        POLICY_DECISION, null, LEAF,
                        "mcp.call", "mcp.http.tools.call", actionEnvelope.actionDigest(),
                        "mcp message redacted", NOW);
        return new GovernedMcpHttpTransport.McpExecutionEvidenceContext(route, action, RESULT);
    }

    private static DelegationResourceScope scope(String grant) {
        return new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of(grant));
    }

    private void seedControlPlaneFacts() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO organizations VALUES "
                        + "('org-governed-mcp','Governed MCP','ACTIVE',NULL,0,1,1)");
                statement.executeUpdate("INSERT INTO executor_registry VALUES "
                        + "('executor-governed-mcp','mcp-http',1,0,'AVAILABLE','MANAGED',"
                        + "'registration-governed-mcp','fingerprint-governed-mcp',1,1,1)");
                statement.executeUpdate("INSERT INTO role_definitions VALUES "
                        + "('role-governed-mcp','org-governed-mcp','mcp-role','mcp role',"
                        + "'[]',0,1,1)");
                statement.executeUpdate("INSERT INTO agent_profiles VALUES "
                        + "('profile-governed-mcp','org-governed-mcp','role-governed-mcp',"
                        + "'mcp-profile','test','local',1,0,1,1)");
                statement.executeUpdate("INSERT INTO resource_spaces VALUES "
                        + "('space-governed-mcp','org-governed-mcp','file','/tmp/mcp',0,1,"
                        + "'[]',NULL,'retain-test',0,1,1)");
                statement.executeUpdate("INSERT INTO policy_sets VALUES "
                        + "('policy-governed-mcp','org-governed-mcp',1,'mcp.call',"
                        + "'space-governed-mcp','DENY',1)");
                statement.executeUpdate("INSERT INTO mission_specs VALUES "
                        + "('mission-governed-mcp','org-governed-mcp','space-governed-mcp',"
                        + "'policy-governed-mcp',1,'mcp test','[]','[]','CONFIRMED',1,1,0,1,1)");
                statement.executeUpdate("INSERT INTO plan_versions VALUES "
                        + "('mission-governed-mcp',1,'TEMPLATE','[]',1)");
                statement.executeUpdate("INSERT INTO control_plane_runs("
                        + "run_id,organization_id,mission_id,plan_version,idempotency_key,status,"
                        + "submitted_at,updated_at,organization_version_id) VALUES "
                        + "('run-governed-mcp','org-governed-mcp','mission-governed-mcp',1,"
                        + "'mcp-test-key','RUNNING',1,1,NULL)");
                statement.executeUpdate("INSERT INTO run_nodes VALUES "
                        + "('run-governed-mcp','node-governed-mcp','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-governed-mcp-parent','run-governed-mcp','node-governed-mcp',"
                        + "'profile-governed-mcp','executor-governed-mcp','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-governed-mcp-child','run-governed-mcp','node-governed-mcp',"
                        + "'profile-governed-mcp','executor-governed-mcp','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-governed-mcp-leaf','run-governed-mcp','node-governed-mcp',"
                        + "'profile-governed-mcp','executor-governed-mcp','RUNNING',1,1)");
            }
            return null;
        });
        evidence = new AdapterExecutionEvidenceRepository(database);
    }

    private final class StubHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                postRequests.incrementAndGet();
            }
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":\"mcp-1\","
                    + "\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}}")
                    .getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
    }

    private static final class NotFoundHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        }
    }
}
