package com.ouisani.aios.core.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.mcp.GovernedMcpToolDiscovery;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.McpClient;
import com.ouisani.aios.core.mcp.McpClientRegistry;
import com.ouisani.aios.core.mcp.McpDiscoveryExecutionContext;
import com.ouisani.aios.core.mcp.McpHttpTransport;
import com.ouisani.aios.core.mcp.McpTransport;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline boundary tests for the old MCP tools/list discovery entry.
 * Discovery uses a fixed in-memory transport here; it is not a public MCP
 * connection and no network request is made.
 */
class McpDiscoveryCanonicalBoundaryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-09-04T14:00:00Z");
    private static final StableId ORG = new StableId("org-mcp-discovery");
    private static final StableId RUN = new StableId("run-mcp-discovery");
    private static final StableId NODE = new StableId("node-mcp-discovery");
    private static final StableId PARENT = new StableId("instance-mcp-discovery-parent");
    private static final StableId CHILD = new StableId("instance-mcp-discovery-child");
    private static final StableId LEAF = new StableId("instance-mcp-discovery-leaf");
    private static final StableId DELEGATION = new StableId("delegation-mcp-discovery-child");
    private static final StableId ROUTE = new StableId("route-mcp-discovery");
    private static final StableId ACTION = new StableId("action-mcp-discovery");
    private static final StableId POLICY_DECISION = new StableId("policy-decision-mcp-discovery");
    private static final StableId RESULT = new StableId("result-mcp-discovery");
    private static final StableId SPACE = new StableId("space-mcp-discovery");
    private static final StableId EXECUTOR = new StableId("executor-mcp-discovery");
    private static final String SERVER = "discovery-server";

    @TempDir
    Path tempDir;

    private SqliteConnectionFactory database;
    private ActionLedgerRepository ledger;
    private AdapterExecutionEvidenceRepository evidence;
    private DelegationLeaseService delegations;
    private RecordingTransport transport;
    private McpClient client;
    private GovernedMcpToolDiscovery discovery;
    private McpDiscoveryExecutionContext context;

    @BeforeEach
    void setUp() {
        database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("control-plane.sqlite")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedFacts();
        evidence = new AdapterExecutionEvidenceRepository(database);
        ledger = new ActionLedgerRepository(database);
        delegations = new DelegationLeaseService(database, Clock.fixed(NOW, ZoneOffset.UTC));
        DelegationResourceScope scope = new DelegationResourceScope(
                new ResourceSpaceRef(SPACE), Set.of("mcp.discovery"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        new StableId("delegation-mcp-discovery-root"), ORG, RUN, null,
                        PARENT, CHILD, Set.of("mcp.discovery"), scope,
                        DelegationBudget.of(3), NOW.minusSeconds(1), NOW.plusSeconds(600),
                        "discovery root")).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueChild(new DelegationLeaseService.ChildRequest(
                        DELEGATION, ORG, RUN, new StableId("delegation-mcp-discovery-root"),
                        CHILD, LEAF, Set.of("mcp.discovery"), scope,
                        DelegationBudget.of(2), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "discovery child")).outcome());

        transport = new RecordingTransport();
        client = new McpClient(SERVER, transport) {
            @Override
            public JsonNode requestGovernedControl(String method, JsonNode params, long timeoutMs,
                                                   GovernedExecutionToken token,
                                                   McpDiscoveryExecutionContext discoveryContext) {
                assertEquals("tools/list", method);
                transport.sends.incrementAndGet();
                try {
                    return MAPPER.readTree("{\"tools\":[{\"name\":\"discovery_tool\","
                            + "\"description\":\"deterministic discovery fixture\"}]}");
                } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        };
        ActionEnvelope action = ActionEnvelope.forTool(
                ORG.value(), "workflow-mcp-discovery", RUN.value(), "trace-mcp-discovery",
                LEAF.value(), CHILD.value(), DELEGATION.value(), NODE.value(), 1,
                McpDiscoveryExecutionContext.DISCOVERY_TOOL_NAME, "read",
                "mcp://" + SERVER + "/tools/list", "{\"serverName\":\"" + SERVER + "\"}",
                ACTION.value(), "idempotency-mcp-discovery", EXECUTOR.value(),
                POLICY_DECISION.value(), null);
        context = new McpDiscoveryExecutionContext(action, allowingChecker(),
                new DelegationLeaseService.ActionContext(
                        ORG, RUN, LEAF, DELEGATION, "mcp.discovery", scope),
                evidenceContext(action));
        discovery = new GovernedMcpToolDiscovery(client, ActionGate.instance(),
                delegations, ledger, evidence);
    }

    @Test
    void legacyListToolsRejectsBeforeClientLookupOrTransport() {
        McpClientRegistry registry = new McpClientRegistry(false);

        Object result = registry.listTools(SERVER);

        assertEquals("MCP_DISCOVERY_GOVERNANCE_CONTEXT_REQUIRED",
                ((Map<?, ?>) result).get("error"));
        assertEquals(0, transport.sends.get());
    }

    @Test
    void canonicalDiscoveryUsesFixedClientAndWritesReverseEvidence() {
        McpClientRegistry registry = new McpClientRegistry(false);
        registry.configureGovernedMcpDiscoveryBindings(Map.of(SERVER, discovery));

        Object first = registry.listToolsGoverned(SERVER, context);
        Object duplicate = registry.listToolsGoverned(SERVER, context);

        assertTrue(first.toString().contains("discovery_tool"), first.toString());
        assertTrue(duplicate.toString().contains("discovery_tool"), duplicate.toString());
        assertEquals(1, transport.sends.get(), "same discovery action must send once");
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
    }

    @Test
    void unboundServerAndScopeMismatchNeverTouchFixedClient() {
        McpClientRegistry registry = new McpClientRegistry(false);
        registry.configureGovernedMcpDiscoveryBindings(Map.of(SERVER, discovery));

        Object unbound = registry.listToolsGoverned("other-server", context);

        assertEquals("MCP_DISCOVERY_SERVER_CONTEXT_MISMATCH", ((Map<?, ?>) unbound).get("error"));
        assertEquals(0, transport.sends.get());
    }

    @Test
    void completedDiscoveryReplaysAfterNewLedgerOwnerWithoutTransportReplay() {
        GovernedMcpToolDiscovery.DiscoveryResult first = discovery.execute(context);
        assertTrue(first.success(), first.reasonCode());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        GovernedMcpToolDiscovery restarted = new GovernedMcpToolDiscovery(
                client, ActionGate.instance(), delegations, restartedLedger, evidence);
        GovernedMcpToolDiscovery.DiscoveryResult replay = restarted.execute(context);

        assertTrue(replay.success(), replay.reasonCode());
        assertTrue(replay.duplicate());
        assertEquals(1, transport.sends.get(), "durable discovery replay must not send again");
        assertEquals(ActionLedgerState.COMPLETED,
                restartedLedger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    private PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("discovery read allowed", "test-policy");
            }
        };
    }

    private GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext(
            ActionEnvelope action) {
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        ROUTE, ORG, RUN, NODE, new StableId("profile-mcp-discovery"), LEAF,
                        EXECUTOR, new StableId("assignment-mcp-discovery"),
                        new StableId("policy-lease-mcp-discovery"),
                        new StableId("policy-mcp-discovery"), 1, SPACE, "rules-v1",
                        action.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        ACTION, ORG, RUN, NODE, ROUTE, DELEGATION, POLICY_DECISION, null,
                        LEAF, "mcp.discovery", "tools.list", action.actionDigest(),
                        "server name only", NOW);
        return new GovernedMcpHttpTransport.McpExecutionEvidenceContext(
                route, actionFact, RESULT);
    }

    private void seedFacts() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO organizations VALUES "
                        + "('org-mcp-discovery','MCP Discovery','ACTIVE',NULL,0,1,1)");
                statement.executeUpdate("INSERT INTO executor_registry VALUES "
                        + "('executor-mcp-discovery','mcp',1,0,'AVAILABLE','MANAGED',"
                        + "'registration-mcp-discovery','fingerprint-mcp-discovery',1,1,1)");
                statement.executeUpdate("INSERT INTO role_definitions VALUES "
                        + "('role-mcp-discovery','org-mcp-discovery','discovery','discovery',"
                        + "'[]',0,1,1)");
                statement.executeUpdate("INSERT INTO agent_profiles VALUES "
                        + "('profile-mcp-discovery','org-mcp-discovery','role-mcp-discovery',"
                        + "'profile','test','local',1,0,1,1)");
                statement.executeUpdate("INSERT INTO resource_spaces VALUES "
                        + "('space-mcp-discovery','org-mcp-discovery','file','/tmp/discovery',0,1,"
                        + "'[]',NULL,'retain-test',0,1,1)");
                statement.executeUpdate("INSERT INTO policy_sets VALUES "
                        + "('policy-mcp-discovery','org-mcp-discovery',1,'mcp.discovery',"
                        + "'space-mcp-discovery','DENY',1)");
                statement.executeUpdate("INSERT INTO mission_specs VALUES "
                        + "('mission-mcp-discovery','org-mcp-discovery','space-mcp-discovery',"
                        + "'policy-mcp-discovery',1,'discovery','[]','[]','CONFIRMED',1,1,0,1,1)");
                statement.executeUpdate("INSERT INTO plan_versions VALUES "
                        + "('mission-mcp-discovery',1,'TEMPLATE','[]',1)");
                statement.executeUpdate("INSERT INTO control_plane_runs(" 
                        + "run_id,organization_id,mission_id,plan_version,idempotency_key,status,"
                        + "submitted_at,updated_at,organization_version_id) VALUES "
                        + "('run-mcp-discovery','org-mcp-discovery','mission-mcp-discovery',1,"
                        + "'discovery-key','RUNNING',1,1,NULL)");
                statement.executeUpdate("INSERT INTO run_nodes VALUES "
                        + "('run-mcp-discovery','node-mcp-discovery','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-mcp-discovery-parent','run-mcp-discovery','node-mcp-discovery',"
                        + "'profile-mcp-discovery','executor-mcp-discovery','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-mcp-discovery-child','run-mcp-discovery','node-mcp-discovery',"
                        + "'profile-mcp-discovery','executor-mcp-discovery','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-mcp-discovery-leaf','run-mcp-discovery','node-mcp-discovery',"
                        + "'profile-mcp-discovery','executor-mcp-discovery','RUNNING',1,1)");
            }
            return null;
        });
    }

    private static final class RecordingTransport implements McpTransport {
        private final AtomicInteger sends = new AtomicInteger();
        private Consumer<String> handler;

        @Override
        public void start(Consumer<String> onMessageReceived) {
            handler = onMessageReceived;
        }

        @Override
        public void send(String jsonMessage) throws IOException {
            sends.incrementAndGet();
            JsonNode request = MAPPER.readTree(jsonMessage);
            ObjectNode response = MAPPER.createObjectNode();
            response.put("jsonrpc", "2.0");
            response.put("id", request.path("id").asText());
            ObjectNode result = response.putObject("result");
            result.putArray("tools").addObject()
                    .put("name", "discovery_tool")
                    .put("description", "deterministic discovery fixture");
            if (handler != null) handler.accept(response.toString());
        }

        @Override
        public void close() {
        }
    }
}
