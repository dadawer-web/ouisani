package com.ouisani.aios.core.remote;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline contract tests for the one P0-11-B/C remote leaf slice. */
class GovernedModalRestExecutorTest {

    private static final Instant NOW = Instant.parse("2026-08-25T05:00:00Z");
    private static final StableId ORG = new StableId("org-governed-modal");
    private static final StableId RUN = new StableId("run-governed-modal");
    private static final StableId NODE = new StableId("node-governed-modal");
    private static final StableId PARENT = new StableId("instance-governed-parent");
    private static final StableId CHILD = new StableId("instance-governed-child");
    private static final StableId LEAF = new StableId("instance-governed-leaf");
    private static final StableId DELEGATION = new StableId("delegation-governed-child");
    private static final StableId ROUTE = new StableId("route-governed-modal");
    private static final StableId ACTION = new StableId("action-governed-modal");
    private static final StableId POLICY_DECISION = new StableId("policy-decision-governed-modal");
    private static final StableId RESULT = new StableId("result-governed-modal");
    private static final StableId SPACE = new StableId("space-governed-modal");
    private static final StableId EXECUTOR = new StableId("executor-governed-modal");

    @TempDir
    Path tempDir;

    private HttpServer server;
    private AtomicInteger requests;
    private SqliteConnectionFactory database;
    private DelegationLeaseService delegations;
    private ActionLedgerRepository ledger;
    private AdapterExecutionEvidenceRepository evidence;
    private GovernedModalRestExecutor governed;
    private RemoteExecutorConfig config;
    private ActionEnvelope envelope;
    private DelegationLeaseService.ActionContext delegationContext;
    private GovernedModalRestExecutor.RemoteExecutionEvidenceContext evidenceContext;

    @BeforeEach
    void setUp() throws Exception {
        requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/exec", new StubHandler());
        server.start();

        database = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("control-plane.sqlite")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedControlPlaneFacts();

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        delegations = new DelegationLeaseService(database, clock);
        DelegationResourceScope scope = scope("remote:modal");
        DelegationLeaseService.ServiceResult<?> root = delegations.issueRoot(
                new DelegationLeaseService.RootRequest(
                        new StableId("delegation-governed-root"), ORG, RUN, null, PARENT, CHILD,
                        Set.of("remote.execute"), scope, DelegationBudget.of(3),
                        NOW.minusSeconds(1), NOW.plusSeconds(600), "remote leaf test root"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, root.outcome(), root.reasonCode());
        DelegationLeaseService.ServiceResult<?> child = delegations.issueChild(
                new DelegationLeaseService.ChildRequest(
                        DELEGATION, ORG, RUN, new StableId("delegation-governed-root"),
                        CHILD, LEAF, Set.of("remote.execute"), scope, DelegationBudget.of(1),
                        NOW.minusSeconds(1), NOW.plusSeconds(300), "remote leaf test child"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, child.outcome(), child.reasonCode());

        delegationContext = new DelegationLeaseService.ActionContext(
                ORG, RUN, LEAF, DELEGATION, "remote.execute", scope);
        config = RemoteExecutorConfig.modalRest(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/exec",
                "run", "token-id-not-logged", "token-secret-not-logged");
        GovernedModalRestExecutor.RemoteCommandInput input =
                new GovernedModalRestExecutor.RemoteCommandInput(config, "echo governed", "/work");
        envelope = ActionEnvelope.forTool(ORG.value(), "workflow-governed-modal", RUN.value(),
                "trace-governed-modal", LEAF.value(), CHILD.value(), DELEGATION.value(),
                NODE.value(), 1, GovernedModalRestExecutor.TOOL_NAME, "execute",
                "modal-endpoint", input.toJson(), ACTION.value(),
                "idempotency-governed-modal", EXECUTOR.value(), POLICY_DECISION.value(), null);
        evidenceContext = evidenceContext(envelope);
        ledger = new ActionLedgerRepository(database);
        governed = new GovernedModalRestExecutor(new ModalRestExecutor(HttpClient.newHttpClient()),
                ActionGate.instance(), delegations, ledger, evidence);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void legacyRemotePortFailsClosedWithoutHttpRequest() {
        RemoteResult result = new ModalRestExecutor(HttpClient.newHttpClient())
                .execute(config, "echo legacy", "/work");

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("governance context"));
        assertEquals(0, requests.get());
    }

    @Test
    void missingDelegationOrEvidenceIsDeniedBeforeRemoteSideEffect() {
        GovernedModalRestExecutor.ExecutionResult missingDelegation = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(), null,
                evidenceContext);
        GovernedModalRestExecutor.ExecutionResult missingEvidence = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, null);

        assertEquals("delegation_context_missing", missingDelegation.reasonCode());
        assertEquals("evidence_context_missing_or_mismatched", missingEvidence.reasonCode());
        assertEquals(0, requests.get(), "缺少完整治理事实不得触发远程副作用");
    }

    @Test
    void governedExecutionPersistsLineageAndDuplicateIsOneHttpRequest() {
        GovernedModalRestExecutor.ExecutionResult first = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);
        GovernedModalRestExecutor.ExecutionResult duplicate = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);

        assertTrue(first.success(), first.reasonCode());
        assertTrue(duplicate.success(), duplicate.reasonCode());
        assertTrue(duplicate.duplicate());
        assertEquals(1, requests.get(), "同一 action identity 只允许一个 HTTP 副作用");
        assertTrue(evidence.actionExists(ORG, RUN, ACTION));
        assertTrue(evidence.resultExists(ORG, RUN, RESULT));
        AdapterExecutionEvidenceRepository.ResultFact stored = evidence
                .findResult(ORG, RUN, RESULT).orElseThrow();
        assertEquals(EXECUTOR, stored.executorId());
        assertEquals(DELEGATION, stored.delegationId());
        assertEquals(ACTION, stored.actionId());
        assertEquals("SUCCEEDED", stored.resultStatus());
    }

    @Test
    void completedRemoteActionReplaysAfterRestartAndEvidenceIsReverseLookupable() {
        GovernedModalRestExecutor.ExecutionResult first = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);
        assertTrue(first.success(), first.reasonCode());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        GovernedModalRestExecutor restarted = new GovernedModalRestExecutor(
                new ModalRestExecutor(HttpClient.newHttpClient()), ActionGate.instance(),
                delegations, restartedLedger, evidence);
        GovernedModalRestExecutor.ExecutionResult replay = restarted.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);

        assertTrue(replay.success(), replay.reasonCode());
        assertTrue(replay.duplicate());
        assertFalse(replay.executed());
        assertEquals(1, requests.get(), "重启后的已完成 Modal 动作不得再次发送 HTTP");

        com.ouisani.aios.core.controlplane.domain.action.ActionRecord storedAction =
                restartedLedger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow();
        assertEquals(ActionLedgerState.COMPLETED, storedAction.state());
        assertEquals(EXECUTOR, storedAction.executorId());
        assertEquals(DELEGATION, storedAction.delegationId());
        assertEquals(POLICY_DECISION, storedAction.policyDecisionId());
        assertEquals("ledger-result:" + ACTION.value(), storedAction.resultRef());

        AdapterExecutionEvidenceRepository.ExecutionEvidence reverse = evidence
                .findExecutionEvidenceByAction(ORG, RUN, ACTION).orElseThrow();
        assertEquals(EXECUTOR, reverse.route().executorId());
        assertEquals(LEAF, reverse.action().agentInstanceId());
        assertEquals(DELEGATION, reverse.action().delegationId());
        assertEquals(POLICY_DECISION, reverse.action().policyDecisionId());
        assertEquals(ACTION, reverse.result().actionId());
        assertEquals(RESULT, reverse.result().resultId());
        assertEquals("SUCCEEDED", reverse.result().resultStatus());
    }

    @Test
    void executingRemoteClaimBecomesInDoubtAfterRestartAndNeverCallsHttp() {
        ActionLedgerRepository.ClaimResult claimed = ledger.claim(
                new ActionLedgerRepository.ClaimCommand(
                        envelope.actionId(), envelope.idempotencyKey(), envelope.actionDigest(),
                        ORG, RUN, NODE, LEAF, EXECUTOR, DELEGATION, POLICY_DECISION, null,
                        GovernedModalRestExecutor.TOOL_NAME, GovernedModalRestExecutor.TOOL_NAME,
                        envelope.target(), 1, NOW));
        assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        GovernedModalRestExecutor restarted = new GovernedModalRestExecutor(
                new ModalRestExecutor(HttpClient.newHttpClient()), ActionGate.instance(),
                delegations, restartedLedger, evidence);
        GovernedModalRestExecutor.ExecutionResult result = restarted.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);

        assertFalse(result.success());
        assertEquals("action_in_doubt", result.reasonCode());
        assertEquals(0, requests.get(), "重启后 IN_DOUBT 不得自动重发远程副作用");
        assertEquals(ActionLedgerState.IN_DOUBT,
                restartedLedger.findByActionId(ORG, RUN, ACTION.value()).orElseThrow().state());
    }

    @Test
    void changedCommandUnderSameActionIdentityIsRejectedAndDoesNotReplay() {
        GovernedModalRestExecutor.ExecutionResult first = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);
        GovernedModalRestExecutor.ExecutionResult changed = governed.execute(
                envelope, config, "echo changed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), allowingChecker(),
                delegationContext, evidenceContext);

        assertTrue(first.success());
        assertEquals("action_digest_invalid", changed.reasonCode());
        assertFalse(changed.executed());
        assertEquals(1, requests.get());
    }

    @Test
    void policyDenialIsRecordedAndNeverReachesHttp() {
        GovernedModalRestExecutor.ExecutionResult denied = governed.execute(
                envelope, config, "echo governed", "/work",
                new ToolContext(LEAF.value(), null, "/work"), denyingChecker(),
                delegationContext, evidenceContext);

        assertFalse(denied.success());
        assertFalse(denied.executed());
        assertEquals(0, requests.get());
        assertEquals("REJECTED", evidence.findResult(ORG, RUN, RESULT).orElseThrow().resultStatus());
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
            public <I extends com.ouisani.aios.core.tool.ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.deny("test policy deny", "test");
            }
        };
    }

    private GovernedModalRestExecutor.RemoteExecutionEvidenceContext evidenceContext(
            ActionEnvelope actionEnvelope) {
        AdapterExecutionEvidenceRepository.RouteFact route =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        ROUTE, ORG, RUN, NODE, new StableId("profile-governed-modal"), LEAF,
                        EXECUTOR, new StableId("assignment-lease-governed-modal"),
                        new StableId("policy-lease-governed-modal"),
                        new StableId("policy-governed-modal"), 1, SPACE, "policy.v1",
                        actionEnvelope.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact action =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        ACTION, ORG, RUN, NODE, ROUTE, DELEGATION,
                        POLICY_DECISION, null, LEAF,
                        "remote.execute", "modal-rest.execute", actionEnvelope.actionDigest(),
                        "remote command redacted", NOW);
        return new GovernedModalRestExecutor.RemoteExecutionEvidenceContext(route, action, RESULT);
    }

    private static DelegationResourceScope scope(String grant) {
        return new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of(grant));
    }

    private void seedControlPlaneFacts() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO organizations VALUES "
                        + "('org-governed-modal','Governed Modal','ACTIVE',NULL,0,1,1)");
                statement.executeUpdate("INSERT INTO executor_registry VALUES "
                        + "('executor-governed-modal','modal-rest',1,0,'AVAILABLE','MANAGED',"
                        + "'registration-governed-modal','fingerprint-governed-modal',1,1,1)");
                statement.executeUpdate("INSERT INTO role_definitions VALUES "
                        + "('role-governed-modal','org-governed-modal','remote-role','remote role',"
                        + "'[]',0,1,1)");
                statement.executeUpdate("INSERT INTO agent_profiles VALUES "
                        + "('profile-governed-modal','org-governed-modal','role-governed-modal',"
                        + "'remote-profile','test','local',1,0,1,1)");
                statement.executeUpdate("INSERT INTO resource_spaces VALUES "
                        + "('space-governed-modal','org-governed-modal','file','/tmp/remote',0,1,"
                        + "'[]',NULL,'retain-test',0,1,1)");
                statement.executeUpdate("INSERT INTO policy_sets VALUES "
                        + "('policy-governed-modal','org-governed-modal',1,'remote.execute',"
                        + "'space-governed-modal','DENY',1)");
                statement.executeUpdate("INSERT INTO mission_specs VALUES "
                        + "('mission-governed-modal','org-governed-modal','space-governed-modal',"
                        + "'policy-governed-modal',1,'remote test','[]','[]','CONFIRMED',1,1,0,1,1)");
                statement.executeUpdate("INSERT INTO plan_versions VALUES "
                        + "('mission-governed-modal',1,'TEMPLATE','[]',1)");
                statement.executeUpdate("INSERT INTO control_plane_runs("
                        + "run_id,organization_id,mission_id,plan_version,idempotency_key,status,"
                        + "submitted_at,updated_at,organization_version_id) VALUES "
                        + "('run-governed-modal','org-governed-modal','mission-governed-modal',1,"
                        + "'remote-test-key','RUNNING',1,1,NULL)");
                statement.executeUpdate("INSERT INTO run_nodes VALUES "
                        + "('run-governed-modal','node-governed-modal','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-governed-parent','run-governed-modal','node-governed-modal',"
                        + "'profile-governed-modal','executor-governed-modal','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-governed-child','run-governed-modal','node-governed-modal',"
                        + "'profile-governed-modal','executor-governed-modal','RUNNING',1,1)");
                statement.executeUpdate("INSERT INTO agent_instances VALUES "
                        + "('instance-governed-leaf','run-governed-modal','node-governed-modal',"
                        + "'profile-governed-modal','executor-governed-modal','RUNNING',1,1)");
            }
            return null;
        });
        evidence = new AdapterExecutionEvidenceRepository(database);
    }

    private final class StubHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"result\":\"remote-ok\"}".getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
    }
}
