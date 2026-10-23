package com.ouisani.aios.core.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.mcp.DurableMcpHttpConnectionBoundary;
import com.ouisani.aios.core.mcp.GovernedMcpGateway;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.GovernedMcpToolDiscovery;
import com.ouisani.aios.core.mcp.McpClient;
import com.ouisani.aios.core.mcp.McpDiscoveryExecutionContext;
import com.ouisani.aios.core.mcp.McpHttpTransport;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Process conformance for P4-05.
 *
 * <p>The MCP server is a separate standard-library Python process.  The Java
 * side uses the production HTTP client, canonical connection boundary,
 * discovery facade, MCP gateway, Action Gate, SQLite Action Ledger and
 * Evidence repository.  This is deliberately not an in-process fake.</p>
 */
class McpPythonProcessConformanceTest {
    /** Keep the fixed test clock inside the action/lease validity window. */
    private static final Instant NOW = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String SERVER = "python-process-mcp";
    private static final String PROTOCOL = "2024-11-05";
    private static final StableId ORG = new StableId("org-mcp-process");
    private static final StableId RUN = new StableId("run-mcp-process");
    private static final StableId NODE = new StableId("node-mcp-process");
    private static final StableId PARENT = new StableId("instance-mcp-process-parent");
    private static final StableId CHILD = new StableId("instance-mcp-process-child");
    private static final StableId LEAF = new StableId("instance-mcp-process-leaf");
    private static final StableId DELEGATION = new StableId("delegation-mcp-process-child");
    private static final StableId EXECUTOR = new StableId("executor-mcp-process");
    private static final StableId POLICY = new StableId("policy-mcp-process");
    private static final StableId SPACE = new StableId("space-mcp-process");
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    private Process serverProcess;
    private Path serverReady;
    private Path serverLog;
    private String processSecret;
    private String endpoint;
    private SqliteConnectionFactory database;
    private DelegationLeaseService delegations;
    private ActionLedgerRepository ledger;
    private AdapterExecutionEvidenceRepository evidence;
    private McpHttpTransport transport;
    private McpClient client;
    private GovernedMcpGateway gateway;
    private DelegationLeaseService.ActionContext delegationContext;
    private AtomicReference<String> observedSchemaDigest;

    @BeforeEach
    void setUp() throws Exception {
        Path repository = repositoryRoot();
        String python = findPython();
        processSecret = "mcp-process-" + UUID.randomUUID();
        serverReady = tempDir.resolve("mcp-ready.json");
        serverLog = tempDir.resolve("mcp-process.log");
        Path script = repository.resolve("aios-sdk-python/tests/mcp_http_process_server.py");
        ProcessBuilder builder = new ProcessBuilder(
                python, script.toString(), "--port", "0", "--ready-file", serverReady.toString());
        builder.directory(repository.resolve("aios-sdk-python").toFile());
        builder.environment().put("MCP_PROCESS_SECRET", processSecret);
        builder.redirectErrorStream(true);
        builder.redirectOutput(serverLog.toFile());
        serverProcess = builder.start();
        JsonNode ready = waitForReady();
        assertEquals("127.0.0.1", ready.path("host").asText());
        endpoint = ready.path("url").asText();
        assertTrue(endpoint.startsWith("http://127.0.0.1:"));

        database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("control-plane.sqlite")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedControlPlaneFacts();
        ledger = new ActionLedgerRepository(database);
        evidence = new AdapterExecutionEvidenceRepository(database);
        delegations = new DelegationLeaseService(database, CLOCK);
        issueDelegations();
        delegationContext = new DelegationLeaseService.ActionContext(
                ORG, RUN, LEAF, DELEGATION, "mcp.call",
                new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of("mcp.call")));

        transport = new McpHttpTransport(endpoint,
                Map.of("Authorization", "Bearer " + processSecret));
        client = new McpClient(SERVER, transport);
        ActionEnvelope connectionAction = action(
                "action-mcp-process-connect", "idem-mcp-process-connect",
                McpHttpTransport.HTTP_CONNECTION_TOOL_NAME, "connect",
                "mcp-http://" + SERVER,
                McpHttpTransport.endpointParameters(SERVER, McpHttpTransport.endpointDigest(endpoint)));
        String endpointDigest = McpHttpTransport.endpointDigest(endpoint);
        DurableMcpHttpConnectionBoundary connectionBoundary =
                new DurableMcpHttpConnectionBoundary(ledger, evidence, CLOCK);
        transport.configureCanonicalBoundary(connectionBoundary);
        McpHttpTransport.CanonicalHttpConnectionContext connectionContext =
                new McpHttpTransport.CanonicalHttpConnectionContext(
                        connectionAction, GovernedExecutionToken.issue(connectionAction), SERVER,
                        "event-mcp-process-connect", endpointDigest,
                        evidenceContext(connectionAction));
        client.connectHttpGoverned(connectionContext);

        GovernedMcpHttpTransport governedTransport = new GovernedMcpHttpTransport(
                client, ActionGate.instance(), delegations, ledger, evidence);
        observedSchemaDigest = new AtomicReference<>();
        GovernedMcpToolDiscovery discovery = new GovernedMcpToolDiscovery(
                client, ActionGate.instance(), delegations, ledger, evidence);
        gateway = new GovernedMcpGateway(
                SERVER, SERVER, PROTOCOL, new SecretRef("mcp-process-session"),
                GovernedMcpGateway.DiscoveryPort.governed(discovery),
                GovernedMcpGateway.CallPort.governed(
                        governedTransport, transport::isRunning, request -> observedSchemaDigest.get()),
                (serverIdentity, toolName, schema) -> "read_value".equals(toolName), CLOCK);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (client != null) client.disconnect();
        if (transport != null) transport.close();
        if (serverProcess != null && serverProcess.isAlive()) {
            serverProcess.destroy();
            if (!serverProcess.waitFor(5, TimeUnit.SECONDS)) serverProcess.destroyForcibly();
        }
        if (serverLog != null && Files.exists(serverLog)) {
            assertFalse(Files.readString(serverLog).contains(processSecret),
                    "MCP credential must not be present in the process log");
        }
    }

    @Test
    void independentPythonMcpProcessUsesCanonicalDiscoveryAndExecutionBoundary() throws Exception {
        GovernedMcpGateway.DiscoveryResult discovered = gateway.discover(discoveryContext("discovery-one"));
        assertTrue(discovered.success(), discovered.reasonCode());
        assertEquals("GOVERNED", discovered.manifest().find("read_value").orElseThrow()
                .verifiedGovernance().name());
        assertEquals("MANAGED", discovered.manifest().find("write_value").orElseThrow()
                .verifiedGovernance().name());
        String readDigest = discovered.manifest().find("read_value").orElseThrow().schemaDigest();
        observedSchemaDigest.set(readDigest);

        GovernedMcpGateway.ExecutionResult read = gateway.execute(request(
                "read_value", "{\"query\":\"external\",\"value\":\"safe\"}",
                readDigest, "action-mcp-process-read", "idem-mcp-process-read", allowingChecker()));
        assertTrue(read.success(), read.reasonCode());
        assertTrue(read.resultSummary().contains("external process read"), read.resultSummary());
        JsonNode firstMetrics = metrics();
        assertEquals(1, firstMetrics.path("toolsList").asInt());
        assertEquals(1, firstMetrics.path("toolsCall").asInt());
        assertEquals(0, firstMetrics.path("writeCalls").asInt());

        GovernedMcpGateway.ExecutionResult pendingWrite = gateway.execute(request(
                "write_value", "{\"value\":\"must wait\"}",
                discovered.manifest().find("write_value").orElseThrow().schemaDigest(),
                "action-mcp-process-write", "idem-mcp-process-write", askingChecker()));
        assertFalse(pendingWrite.success());
        assertTrue(pendingWrite.reasonCode().startsWith("mcp_"), pendingWrite.reasonCode());
        assertEquals(0, metrics().path("writeCalls").asInt(),
                "pending high-risk write must not reach the external MCP process");

        GovernedMcpGateway.ExecutionResult duplicateOne = gateway.execute(request(
                "read_value", "{\"query\":\"external\",\"value\":\"safe\",\"responseMode\":\"duplicate\"}",
                readDigest, "action-mcp-process-duplicate-one", "idem-mcp-process-duplicate-one", allowingChecker()));
        GovernedMcpGateway.ExecutionResult duplicateTwo = gateway.execute(request(
                "read_value", "{\"query\":\"external\",\"value\":\"safe\",\"responseMode\":\"duplicate\"}",
                readDigest, "action-mcp-process-duplicate-two", "idem-mcp-process-duplicate-two", allowingChecker()));
        assertTrue(duplicateOne.success(), duplicateOne.reasonCode());
        assertFalse(duplicateTwo.success());
        assertEquals("action_in_doubt", duplicateTwo.reasonCode());

        get("/mutate-schema");
        GovernedMcpGateway.DiscoveryResult changed = gateway.discover(discoveryContext("discovery-after-schema-change"));
        assertFalse(changed.success());
        assertEquals("mcp_schema_changed", changed.reasonCode());
        assertEquals(2, metrics().path("toolsList").asInt());

        transport.close();
        GovernedMcpGateway.ExecutionResult disconnected = gateway.execute(request(
                "read_value", "{\"query\":\"external\",\"value\":\"safe\"}",
                readDigest, "action-mcp-process-disconnected", "idem-mcp-process-disconnected", allowingChecker()));
        assertFalse(disconnected.success());
        assertEquals("mcp_connection_unavailable", disconnected.reasonCode());

        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, "action-mcp-process-read").orElseThrow().state());
        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, new StableId("action-mcp-process-read"))
                .orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(new StableId("action-mcp-process-read"), reverse.result().actionId());
        assertFalse(Files.readString(serverLog).contains(processSecret));
    }

    private GovernedMcpGateway.ExecutionRequest request(String tool, String arguments,
                                                         String schemaDigest, String actionId,
                                                         String idempotencyKey,
                                                         PermissionChecker checker) {
        GovernedMcpGateway.ActionTemplate template = new GovernedMcpGateway.ActionTemplate(
                ORG.value(), "workflow-mcp-process", RUN.value(), "trace-" + actionId,
                LEAF.value(), CHILD.value(), DELEGATION.value(), NODE.value(), 1,
                "write_value".equals(tool) ? "write" : "read", actionId, idempotencyKey,
                EXECUTOR.value(), "policy-decision-" + actionId, null,
                NOW.toEpochMilli(), NOW.plusSeconds(300).toEpochMilli());
        return new GovernedMcpGateway.ExecutionRequest(
                SERVER, tool, arguments, template,
                new ToolContext(LEAF.value(), null, "/tmp/mcp-process"), checker,
                delegationContext, action -> evidenceContext(action), schemaDigest,
                Duration.ofSeconds(10));
    }

    private McpDiscoveryExecutionContext discoveryContext(String suffix) {
        ActionEnvelope action = action("action-mcp-process-" + suffix,
                "idem-mcp-process-" + suffix, GovernedMcpToolDiscovery.TOOL_NAME,
                "read", "mcp://" + SERVER + "/tools/list", "{\"serverName\":\"" + SERVER + "\"}");
        return new McpDiscoveryExecutionContext(action, allowingChecker(), delegationContext,
                evidenceContext(action));
    }

    private ActionEnvelope action(String actionId, String idempotencyKey, String toolName,
                                  String actionType, String target, String parameters) {
        return ActionEnvelope.forTool(ORG.value(), "workflow-mcp-process", RUN.value(),
                "trace-" + actionId, LEAF.value(), CHILD.value(), DELEGATION.value(), NODE.value(),
                1, toolName, actionType, target, parameters, actionId, idempotencyKey,
                EXECUTOR.value(), "policy-decision-" + actionId, null);
    }

    private GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext(
            ActionEnvelope action) {
        StableId actionId = new StableId(action.actionId());
        StableId routeId = new StableId("route-" + action.actionId());
        StableId resultId = new StableId("result-" + action.actionId());
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        routeId, ORG, RUN, NODE, new StableId("profile-mcp-process"), LEAF,
                        EXECUTOR, new StableId("assignment-mcp-process"),
                        new StableId("policy-lease-mcp-process"),
                        POLICY, 1, SPACE, "policy.v1", action.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact fact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        actionId, ORG, RUN, NODE, routeId, DELEGATION,
                        new StableId("policy-decision-" + action.actionId()), null, LEAF,
                        "mcp.call", action.toolName(), action.actionDigest(),
                        "external MCP parameters redacted", NOW);
        return new GovernedMcpHttpTransport.McpExecutionEvidenceContext(route, fact, resultId);
    }

    private PermissionChecker allowingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("process conformance allow", "test");
            }
        };
    }

    private PermissionChecker askingChecker() {
        return new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.ask("external write requires approval", "test");
            }
        };
    }

    private JsonNode waitForReady() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.exists(serverReady)) return JSON.readTree(Files.readString(serverReady));
            if (!serverProcess.isAlive()) {
                throw new IllegalStateException("MCP process exited: " + readLog());
            }
            Thread.sleep(50);
        }
        throw new IllegalStateException("MCP process did not become ready: " + readLog());
    }

    private JsonNode metrics() throws Exception {
        return JSON.readTree(get("/metrics"));
    }

    private String get(String path) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(endpoint.replace("/mcp", path))).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isDirectory(current.resolve("aios-sdk-python"))) return current;
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }

    private String findPython() throws Exception {
        List<String> candidates = List.of(
                System.getenv("PYTHON") == null ? "" : System.getenv("PYTHON"),
                "python", "python3");
        for (String candidate : candidates) {
            if (candidate.isBlank()) continue;
            try {
                Process probe = new ProcessBuilder(candidate, "--version")
                        .redirectErrorStream(true).start();
                if (probe.waitFor(5, TimeUnit.SECONDS) && probe.exitValue() == 0) return candidate;
            } catch (IOException ignored) {
                // Try the next supported launcher.
            }
        }
        throw new IllegalStateException("Python 3 is required for MCP process conformance");
    }

    private String readLog() {
        try {
            return Files.exists(serverLog) ? Files.readString(serverLog) : "<no log>";
        } catch (IOException failure) {
            return "<log unavailable>";
        }
    }

    private void seedControlPlaneFacts() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO organizations VALUES "
                        + "('org-mcp-process','MCP process','ACTIVE',NULL,0,1,1)");
                statement.executeUpdate("INSERT INTO executor_registry VALUES "
                        + "('executor-mcp-process','mcp-http',1,0,'AVAILABLE','MANAGED',"
                        + "'registration-mcp-process','fingerprint-mcp-process',1,1,1)");
                statement.executeUpdate("INSERT INTO role_definitions VALUES "
                        + "('role-mcp-process','org-mcp-process','mcp-role','mcp role',"
                        + "'[]',0,1,1)");
                statement.executeUpdate("INSERT INTO agent_profiles VALUES "
                        + "('profile-mcp-process','org-mcp-process','role-mcp-process',"
                        + "'mcp process profile','test','local',1,0,1,1)");
                statement.executeUpdate("INSERT INTO resource_spaces VALUES "
                        + "('space-mcp-process','org-mcp-process','file','/tmp/mcp-process',0,1,"
                        + "'[]',NULL,'retain-test',0,1,1)");
                statement.executeUpdate("INSERT INTO policy_sets VALUES "
                        + "('policy-mcp-process','org-mcp-process',1,'mcp.call',"
                        + "'space-mcp-process','DENY',1)");
                statement.executeUpdate("INSERT INTO mission_specs VALUES "
                        + "('mission-mcp-process','org-mcp-process','space-mcp-process',"
                        + "'policy-mcp-process',1,'MCP process conformance','[]','[]','CONFIRMED',1,1,0,1,1)");
                statement.executeUpdate("INSERT INTO plan_versions VALUES "
                        + "('mission-mcp-process',1,'TEMPLATE','[]',1)");
                statement.executeUpdate("INSERT INTO control_plane_runs("
                        + "run_id,organization_id,mission_id,plan_version,idempotency_key,status,"
                        + "submitted_at,updated_at,organization_version_id) VALUES "
                        + "('run-mcp-process','org-mcp-process','mission-mcp-process',1,"
                        + "'mcp-process-key','RUNNING',1,1,NULL)");
                statement.executeUpdate("INSERT INTO run_nodes VALUES "
                        + "('run-mcp-process','node-mcp-process','RUNNING',1,1)");
                for (String instance : List.of("instance-mcp-process-parent",
                        "instance-mcp-process-child", "instance-mcp-process-leaf")) {
                    statement.executeUpdate("INSERT INTO agent_instances VALUES "
                            + "('" + instance + "','run-mcp-process','node-mcp-process',"
                            + "'profile-mcp-process','executor-mcp-process','RUNNING',1,1)");
                }
            }
            return null;
        });
    }

    private void issueDelegations() {
        DelegationResourceScope scope = new DelegationResourceScope(
                new ResourceSpaceRef(SPACE), Set.of("mcp.call"));
        DelegationLeaseService.ServiceResult<?> root = delegations.issueRoot(
                new DelegationLeaseService.RootRequest(
                        new StableId("delegation-mcp-process-root"), ORG, RUN, null, PARENT, CHILD,
                        Set.of("mcp.call"), scope, DelegationBudget.of(20),
                        NOW.minusSeconds(1), NOW.plusSeconds(600), "process conformance root"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, root.outcome(), root.reasonCode());
        DelegationLeaseService.ServiceResult<?> child = delegations.issueChild(
                new DelegationLeaseService.ChildRequest(
                        DELEGATION, ORG, RUN, new StableId("delegation-mcp-process-root"),
                        CHILD, LEAF, Set.of("mcp.call"), scope, DelegationBudget.of(10),
                        NOW.minusSeconds(1), NOW.plusSeconds(300), "process conformance child"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, child.outcome(), child.reasonCode());
    }
}
