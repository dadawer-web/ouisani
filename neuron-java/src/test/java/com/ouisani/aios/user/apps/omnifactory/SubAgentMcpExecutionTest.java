package com.ouisani.aios.user.apps.omnifactory;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.GovernedSubAgentSkillExecutor;
import com.ouisani.aios.core.mcp.McpHttpTransport;
import com.ouisani.aios.core.mcp.McpToolExecutionContext;
import com.ouisani.aios.core.mcp.SubAgentSkillExecutionPort;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.syscall.SyscallResponse;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.McpTool;
import com.ouisani.aios.user.apps.omnifactory.WorkflowContext;
import com.ouisani.aios.user.apps.omnifactory.WorkflowNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Caller-level regression tests for the migrated SubAgent MCP skill leaf.
 * The HTTP server is a loopback-only deterministic fixture; no external MCP
 * or model provider is contacted.
 */
class SubAgentMcpExecutionTest {

    private static final Instant NOW = Instant.parse("2026-08-28T05:00:00Z");
    private static final StableId ORG = new StableId("org-subagent-mcp");
    private static final StableId RUN = new StableId("run-subagent-mcp");
    private static final StableId NODE = new StableId("node-subagent-mcp");
    private static final StableId PARENT = new StableId("instance-subagent-parent");
    private static final StableId CHILD = new StableId("instance-subagent-child");
    private static final StableId LEAF = new StableId("instance-subagent-leaf");
    private static final StableId DELEGATION = new StableId("delegation-subagent-child");
    private static final StableId ROUTE = new StableId("route-subagent-mcp");
    private static final StableId ACTION = new StableId("action-subagent-mcp");
    private static final StableId POLICY_DECISION = new StableId("policy-decision-subagent-mcp");
    private static final StableId RESULT = new StableId("result-subagent-mcp");
    private static final StableId SPACE = new StableId("space-subagent-mcp");
    private static final StableId EXECUTOR = new StableId("executor-subagent-mcp");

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
    private DelegationLeaseService.ActionContext delegationContext;

    @BeforeEach
    void setUp() throws Exception {
        postRequests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", new StubHandler());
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
                        new StableId("delegation-subagent-root"), ORG, RUN, null, PARENT, CHILD,
                        Set.of("mcp.call"), scope, DelegationBudget.of(3),
                        NOW.minusSeconds(1), NOW.plusSeconds(600), "subagent test root"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, root.outcome(), root.reasonCode());
        DelegationLeaseService.ServiceResult<?> child = delegations.issueChild(
                new DelegationLeaseService.ChildRequest(
                        DELEGATION, ORG, RUN, new StableId("delegation-subagent-root"),
                        CHILD, LEAF, Set.of("mcp.call"), scope, DelegationBudget.of(1),
                        NOW.minusSeconds(1), NOW.plusSeconds(300), "subagent test child"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, child.outcome(), child.reasonCode());

        delegationContext = new DelegationLeaseService.ActionContext(
                ORG, RUN, LEAF, DELEGATION, "mcp.call", scope);
        transport = new McpHttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", Map.of());
        transport.start(message -> { });
        ledger = new ActionLedgerRepository(database);
        evidence = new AdapterExecutionEvidenceRepository(database);
        governed = new GovernedMcpHttpTransport(transport, ActionGate.instance(),
                delegations, ledger, evidence);
    }

    @AfterEach
    void tearDown() {
        if (transport != null) transport.close();
        if (server != null) server.stop(0);
    }

    @Test
    void legacySubAgentConstructorFailsClosedBeforeMcpPost() {
        SubAgent agent = newSubAgent("sub:mcp.server.safe_tool",
                LEAF.value(), SubAgentSkillExecutionPort.failClosed());

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> agent.executeSingleSkill(Map.of("value", "safe")));

        assertTrue(failure.getMessage().contains("SUBAGENT_GOVERNANCE_CONTEXT_REQUIRED"));
        assertEquals(0, postRequests.get(), "缺少 canonical context 不得触达 MCP");
    }

    @Test
    void governedSubAgentUsesDurableLedgerAndReverseEvidence() {
        McpToolExecutionContext canonical = canonicalContext(
                "workflow-subagent-mcp", ACTION.value(), "{\"value\":\"safe\"}");
        GovernedSubAgentSkillExecutor executor = new GovernedSubAgentSkillExecutor(
                Map.of("server", governed), canonical);
        SubAgent agent = newSubAgent("sub:mcp.server.safe_tool", LEAF.value(), executor);

        agent.executeSingleSkill(Map.of("value", "safe"));
        agent.executeSingleSkill(Map.of("value", "safe"));

        assertEquals(1, postRequests.get(), "同一 SubAgent action 只能产生一次 MCP 副作用");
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
    void completedSubAgentActionReplaysAfterLedgerRepositoryRestart() throws Exception {
        McpToolExecutionContext canonical = canonicalContext(
                "workflow-subagent-restart", ACTION.value(), "{\"value\":\"safe\"}");
        GovernedSubAgentSkillExecutor firstExecutor = new GovernedSubAgentSkillExecutor(
                Map.of("server", governed), canonical);
        newSubAgent("sub:mcp.server.safe_tool", LEAF.value(), firstExecutor)
                .executeSingleSkill(Map.of("value", "safe"));
        assertEquals(1, postRequests.get());

        transport.close();
        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        McpHttpTransport restartedTransport = new McpHttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", Map.of());
        restartedTransport.start(message -> { });
        transport = restartedTransport;
        GovernedMcpHttpTransport restartedGoverned = new GovernedMcpHttpTransport(
                restartedTransport, ActionGate.instance(), delegations,
                restartedLedger, evidence);
        GovernedSubAgentSkillExecutor restartedExecutor = new GovernedSubAgentSkillExecutor(
                Map.of("server", restartedGoverned), canonical);

        newSubAgent("sub:mcp.server.safe_tool", LEAF.value(), restartedExecutor)
                .executeSingleSkill(Map.of("value", "safe"));

        assertEquals(1, postRequests.get(), "重启后已完成 SubAgent action 只能 replay");
        assertEquals(ActionLedgerState.COMPLETED,
                restartedLedger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
        assertEquals(ACTION, evidence.findExecutionEvidenceByAction(ORG, RUN, ACTION)
                .orElseThrow().result().actionId());
    }

    @Test
    void changedSubAgentInputsAreRejectedByActionDigestBeforeMcpPost() {
        McpToolExecutionContext canonical = canonicalContext(
                "workflow-subagent-digest", ACTION.value(), "{\"value\":\"safe\"}");
        GovernedSubAgentSkillExecutor executor = new GovernedSubAgentSkillExecutor(
                Map.of("server", governed), canonical);
        SubAgent agent = newSubAgent("sub:mcp.server.safe_tool", LEAF.value(), executor);

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> agent.executeSingleSkill(Map.of("value", "changed")));

        assertTrue(failure.getMessage().contains("SUBAGENT_MCP_CALL_REJECTED"));
        assertEquals(0, postRequests.get(), "参数 digest 变化必须在 MCP 之前拒绝");
        assertTrue(evidence.findExecutionEvidenceByAction(ORG, RUN, ACTION).isEmpty());
    }

    @Test
    void spoofedSubAgentIdentityIsRejectedBeforeMcpPost() {
        McpToolExecutionContext canonical = canonicalContext(
                "workflow-subagent-identity", ACTION.value(), "{\"value\":\"safe\"}");
        GovernedSubAgentSkillExecutor executor = new GovernedSubAgentSkillExecutor(
                Map.of("server", governed), canonical);
        SubAgent agent = newSubAgent("sub:mcp.server.safe_tool", "spoofed-agent", executor);

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> agent.executeSingleSkill(Map.of("value", "safe")));

        assertTrue(failure.getMessage().contains("SUBAGENT_CANONICAL_IDENTITY_MISMATCH"));
        assertEquals(0, postRequests.get(), "伪造 SubAgent 身份不得触达 MCP");
    }

    private SubAgent newSubAgent(String executorName, String agentId,
                                 SubAgentSkillExecutionPort skillExecutor) {
        WorkflowNode node = new WorkflowNode(NODE.value(), "mcp-worker", executorName);
        return new SubAgent(node, new WorkflowContext(RUN.value()), agentId, skillExecutor);
    }

    private McpToolExecutionContext canonicalContext(String workflowId,
                                                      String actionId,
                                                      String arguments) {
        McpTool.Input callerInput = new McpTool.Input("server", "safe_tool", arguments);
        String message = McpTool.toJsonRpcMessage(callerInput, actionId);
        GovernedMcpHttpTransport.McpMessageInput transportInput =
                new GovernedMcpHttpTransport.McpMessageInput(message);
        ActionEnvelope action = ActionEnvelope.forTool(
                ORG.value(), workflowId, RUN.value(), "trace-" + workflowId,
                LEAF.value(), CHILD.value(), DELEGATION.value(), NODE.value(), 1,
                GovernedMcpHttpTransport.TOOL_NAME, "execute", "mcp://server/safe_tool",
                transportInput.toJson(), actionId, "idempotency-" + actionId,
                EXECUTOR.value(), POLICY_DECISION.value(), null);
        return new McpToolExecutionContext(action, allowingChecker(), delegationContext,
                evidenceContext(action));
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

    private GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext(
            ActionEnvelope action) {
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        ROUTE, ORG, RUN, NODE, new StableId("profile-subagent-mcp"), LEAF,
                        EXECUTOR, new StableId("assignment-lease-subagent-mcp"),
                        new StableId("policy-lease-subagent-mcp"),
                        new StableId("policy-subagent-mcp"), 1, SPACE, "policy.v1",
                        action.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        new StableId(action.actionId()), ORG, RUN, NODE, ROUTE, DELEGATION,
                        POLICY_DECISION, null, LEAF, "mcp.call", "mcp.http.tools.call",
                        action.actionDigest(), "mcp message redacted", NOW);
        return new GovernedMcpHttpTransport.McpExecutionEvidenceContext(
                route, actionFact, RESULT);
    }

    private static DelegationResourceScope scope(String grant) {
        return new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of(grant));
    }

    private void seedControlPlaneFacts() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO organizations VALUES "
                        + "('org-subagent-mcp','SubAgent MCP','ACTIVE',NULL,0,1,1)");
                statement.executeUpdate("INSERT INTO executor_registry VALUES "
                        + "('executor-subagent-mcp','mcp-http',1,0,'AVAILABLE','MANAGED',"
                        + "'registration-subagent-mcp','fingerprint-subagent-mcp',1,1,1)");
                statement.executeUpdate("INSERT INTO role_definitions VALUES "
                        + "('role-subagent-mcp','org-subagent-mcp','mcp-role','mcp role',"
                        + "'[]',0,1,1)");
                statement.executeUpdate("INSERT INTO agent_profiles VALUES "
                        + "('profile-subagent-mcp','org-subagent-mcp','role-subagent-mcp',"
                        + "'subagent-profile','test','local',1,0,1,1)");
                statement.executeUpdate("INSERT INTO resource_spaces VALUES "
                        + "('space-subagent-mcp','org-subagent-mcp','file','/tmp/subagent',0,1,"
                        + "'[]',NULL,'retain-test',0,1,1)");
                statement.executeUpdate("INSERT INTO policy_sets VALUES "
                        + "('policy-subagent-mcp','org-subagent-mcp',1,'mcp.call',"
                        + "'space-subagent-mcp','DENY',1)");
                statement.executeUpdate("INSERT INTO mission_specs VALUES "
                        + "('mission-subagent-mcp','org-subagent-mcp','space-subagent-mcp',"
                        + "'policy-subagent-mcp',1,'subagent test','[]','[]','CONFIRMED',1,1,0,1,1)");
                statement.executeUpdate("INSERT INTO plan_versions VALUES "
                        + "('mission-subagent-mcp',1,'TEMPLATE','[]',1)");
                statement.executeUpdate("INSERT INTO control_plane_runs("
                        + "run_id,organization_id,mission_id,plan_version,idempotency_key,status,"
                        + "submitted_at,updated_at,organization_version_id) VALUES "
                        + "('run-subagent-mcp','org-subagent-mcp','mission-subagent-mcp',1,"
                        + "'subagent-test-key','RUNNING',1,1,NULL)");
                statement.executeUpdate("INSERT INTO run_nodes VALUES "
                        + "('run-subagent-mcp','node-subagent-mcp','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-subagent-parent','run-subagent-mcp','node-subagent-mcp',"
                        + "'profile-subagent-mcp','executor-subagent-mcp','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-subagent-child','run-subagent-mcp','node-subagent-mcp',"
                        + "'profile-subagent-mcp','executor-subagent-mcp','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-subagent-leaf','run-subagent-mcp','node-subagent-mcp',"
                        + "'profile-subagent-mcp','executor-subagent-mcp','RUNNING',1,1)");
            }
            return null;
        });
    }

    private final class StubHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                postRequests.incrementAndGet();
            }
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":\"subagent-action\","
                    + "\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}}")
                    .getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
    }
}
