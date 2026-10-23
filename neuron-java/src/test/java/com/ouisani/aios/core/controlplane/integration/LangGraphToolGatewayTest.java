package com.ouisani.aios.core.controlplane.integration;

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
import com.ouisani.aios.core.permission.SafetyCheckResult;
import com.ouisani.aios.core.recovery.RecoveryAuthorizationManager;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression tests for the LangGraph optional tool node host boundary. */
class LangGraphToolGatewayTest {

    private static final Instant NOW = Instant.parse("2026-09-06T03:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final StableId ORG = new StableId("org-langgraph-gateway");
    private static final StableId RUN = new StableId("run-langgraph-gateway");
    private static final StableId NODE = new StableId("node-langgraph-gateway");
    private static final StableId PARENT = new StableId("instance-langgraph-parent");
    private static final StableId CHILD = new StableId("instance-langgraph-child");
    private static final StableId LEAF = new StableId("instance-langgraph-leaf");
    private static final StableId DELEGATION = new StableId("delegation-langgraph-child");
    private static final StableId EXECUTOR = new StableId("executor-langgraph");
    private static final StableId PROFILE = new StableId("profile-langgraph");
    private static final StableId ROLE = new StableId("role-langgraph");
    private static final StableId SPACE = new StableId("space-langgraph");
    private static final StableId POLICY = new StableId("policy-langgraph");

    @TempDir
    Path tempDir;

    private SqliteConnectionFactory database;
    private DelegationLeaseService delegations;
    private ActionLedgerRepository ledger;
    private AdapterExecutionEvidenceRepository evidence;
    private LangGraphToolGateway gateway;
    private DelegationLeaseService.ActionContext delegationContext;

    @BeforeEach
    void setUp() {
        database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("control-plane.sqlite")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seedControlPlaneFacts();
        delegations = new DelegationLeaseService(database, CLOCK);
        DelegationResourceScope scope = new DelegationResourceScope(
                new ResourceSpaceRef(SPACE), Set.of("langgraph.safe_action"));
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(
                        new StableId("delegation-langgraph-root"), ORG, RUN, null,
                        PARENT, CHILD, Set.of("langgraph.safe_action"), scope,
                        DelegationBudget.of(10), NOW.minusSeconds(1), NOW.plusSeconds(600),
                        "LangGraph gateway root")).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueChild(new DelegationLeaseService.ChildRequest(
                        DELEGATION, ORG, RUN, new StableId("delegation-langgraph-root"),
                        CHILD, LEAF, Set.of("langgraph.safe_action"), scope,
                        DelegationBudget.of(5), NOW.minusSeconds(1), NOW.plusSeconds(300),
                        "LangGraph gateway child")).outcome());
        delegationContext = new DelegationLeaseService.ActionContext(
                ORG, RUN, LEAF, DELEGATION, "langgraph.safe_action", scope);
        ledger = new ActionLedgerRepository(database);
        evidence = new AdapterExecutionEvidenceRepository(database);
        gateway = new LangGraphToolGateway(ActionGate.instance(), delegations, ledger,
                evidence, CLOCK);
    }

    @AfterEach
    void clearRecoveryBoundary() {
        RecoveryAuthorizationManager.instance().clear();
    }

    @Test
    void governedToolUsesActionGateLedgerAndReverseEvidenceAfterRestart() {
        AtomicInteger calls = new AtomicInteger();
        ActionEnvelope envelope = action("action-langgraph-read", "{}", "read");
        LangGraphToolGateway.EvidenceContext facts = facts(envelope, "result-langgraph-read");
        LangGraphToolGateway.Request<ToolInput> request = request(
                envelope, safeTool(calls), facts, new PermissionChecker());

        LangGraphToolGateway.Result first = gateway.request(request);
        assertTrue(first.success(), first.reasonCode());
        assertFalse(first.evidenceGap());
        assertFalse(first.duplicate());
        assertEquals(1, calls.get());
        assertEquals(ActionLedgerState.COMPLETED,
                ledger.findByActionId(ORG, RUN, envelope.actionId()).orElseThrow().state());
        assertNotNull(gateway.findEvidence(facts).orElseThrow().result());

        LangGraphToolGateway.Result replay = gateway.request(request);
        assertTrue(replay.success(), replay.reasonCode());
        assertTrue(replay.duplicate());
        assertEquals(1, calls.get(), "same LangGraph action must not call the leaf twice");

        ActionLedgerRepository restartedLedger = new ActionLedgerRepository(database);
        LangGraphToolGateway restarted = new LangGraphToolGateway(
                ActionGate.instance(), delegations, restartedLedger, evidence, CLOCK);
        LangGraphToolGateway.Result afterRestart = restarted.request(
                request(envelope, safeTool(calls), facts, new PermissionChecker()));
        assertTrue(afterRestart.success(), afterRestart.reasonCode());
        assertTrue(afterRestart.duplicate());
        assertEquals(1, calls.get(), "completed Action Ledger rows replay after restart");
        assertEquals(ActionLedgerState.COMPLETED,
                restartedLedger.findByActionId(ORG, RUN, envelope.actionId()).orElseThrow().state());
        assertEquals(envelope.actionId(), restarted.findEvidence(facts).orElseThrow()
                .action().actionId().value());
    }

    @Test
    void missingCanonicalContextFailsClosedBeforeTool() {
        AtomicInteger calls = new AtomicInteger();
        ActionEnvelope envelope = action("action-langgraph-missing", "{}", "read");
        LangGraphToolGateway.Result result = gateway.request(new LangGraphToolGateway.Request<>(
                envelope, safeTool(calls), () -> "{}",
                new ToolContext(LEAF.value(), null, "/tmp"), new PermissionChecker(),
                null, null));
        assertFalse(result.success());
        assertEquals("CANONICAL_CONTEXT_REQUIRED", result.reasonCode());
        assertEquals(0, calls.get());
    }

    @Test
    void approvalWithoutConsumerProducesRejectedEvidenceAndNoLeafCall() {
        AtomicInteger calls = new AtomicInteger();
        ActionEnvelope envelope = action("action-langgraph-approval", "{}", "execute");
        LangGraphToolGateway.EvidenceContext facts = facts(envelope, "result-langgraph-approval");
        LangGraphToolGateway.Result result = gateway.request(request(
                envelope, approvalTool(calls), facts, new PermissionChecker()));
        assertFalse(result.success());
        assertFalse(result.evidenceGap());
        assertEquals(0, calls.get());
        assertEquals("REJECTED", result.evidence().result().resultStatus());
        assertEquals(envelope.actionId(), gateway.findEvidence(facts).orElseThrow()
                .result().actionId().value());
    }

    @Test
    void evidenceDigestMismatchIsRejectedBeforeTool() {
        AtomicInteger calls = new AtomicInteger();
        ActionEnvelope original = action("action-langgraph-digest", "{}", "read");
        LangGraphToolGateway.EvidenceContext facts = facts(original, "result-langgraph-digest");
        ActionEnvelope changed = action("action-langgraph-digest", "{\"changed\":true}", "read");
        LangGraphToolGateway.Result result = gateway.request(request(
                changed, safeTool(calls), facts, new PermissionChecker()));
        assertFalse(result.success());
        assertEquals("EVIDENCE_CONTEXT_MISMATCH", result.reasonCode());
        assertEquals(0, calls.get());
        assertTrue(gateway.findEvidence(facts).isEmpty());
    }

    private LangGraphToolGateway.Request<ToolInput> request(
            ActionEnvelope envelope, Tool<ToolInput> tool,
            LangGraphToolGateway.EvidenceContext facts, PermissionChecker checker) {
        return new LangGraphToolGateway.Request<>(envelope, tool, () -> envelope.parametersJson(),
                new ToolContext(LEAF.value(), null, "/tmp/langgraph"), checker,
                delegationContext, facts);
    }

    private ActionEnvelope action(String actionId, String parameters, String actionType) {
        return ActionEnvelope.forTool(ORG.value(), "workflow-langgraph", RUN.value(),
                "trace-" + actionId, LEAF.value(), PARENT.value(), DELEGATION.value(),
                NODE.value(), 1, "langgraph.safe_action", actionType,
                "resource://langgraph-safe", parameters, actionId, "idem-" + actionId,
                EXECUTOR.value(), "policy-decision-" + actionId, null);
    }

    private LangGraphToolGateway.EvidenceContext facts(ActionEnvelope action, String resultId) {
        StableId routeId = new StableId("route-" + action.actionId());
        return new LangGraphToolGateway.EvidenceContext(
                new AdapterExecutionEvidenceRepository.RouteFact(
                        routeId, ORG, RUN, NODE, PROFILE, LEAF, EXECUTOR,
                        new StableId("assignment-" + action.actionId()),
                        new StableId("policy-lease-" + action.actionId()), POLICY, 1, SPACE,
                        "policy.v1", action.traceId(), NOW),
                new AdapterExecutionEvidenceRepository.ActionFact(
                        new StableId(action.actionId()), ORG, RUN, NODE, routeId,
                        DELEGATION, new StableId(action.policyDecisionId()), null, LEAF,
                        "langgraph.safe_action", action.actionType(), action.actionDigest(),
                        "LangGraph parameter summary", NOW),
                new StableId(resultId));
    }

    private static Tool<ToolInput> safeTool(AtomicInteger calls) {
        return new Tool<>() {
            @Override public String name() { return "langgraph.safe_action"; }
            @Override public String description() { return "test read action"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return ToolOutput.ok("safe result");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    private static Tool<ToolInput> approvalTool(AtomicInteger calls) {
        return new Tool<>() {
            @Override public String name() { return "langgraph.safe_action"; }
            @Override public String description() { return "test approval action"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return ToolOutput.ok("must not execute");
            }
            @Override public SafetyCheckResult checkPermissionDetailed(
                    ToolInput input, ToolContext context) {
                return SafetyCheckResult.safetyAsk("approval required");
            }
        };
    }

    private void seedControlPlaneFacts() {
        SqliteTransaction.execute(database, connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO organizations VALUES "
                        + "('org-langgraph-gateway','LangGraph gateway','ACTIVE',NULL,0,1,1)");
                statement.executeUpdate("INSERT INTO executor_registry VALUES "
                        + "('executor-langgraph','python-langgraph',1,0,'AVAILABLE','MANAGED',"
                        + "'registration-langgraph','fingerprint-langgraph',1,1,1)");
                statement.executeUpdate("INSERT INTO role_definitions VALUES "
                        + "('role-langgraph','org-langgraph-gateway','LangGraph role',"
                        + "'tool gateway role','[]',0,1,1)");
                statement.executeUpdate("INSERT INTO agent_profiles VALUES "
                        + "('profile-langgraph','org-langgraph-gateway','role-langgraph',"
                        + "'LangGraph profile','test','local',1,0,1,1)");
                statement.executeUpdate("INSERT INTO resource_spaces VALUES "
                        + "('space-langgraph','org-langgraph-gateway','file',"
                        + "'/tmp/langgraph',0,1,'[]',NULL,'retain-test',0,1,1)");
                statement.executeUpdate("INSERT INTO policy_sets VALUES "
                        + "('policy-langgraph','org-langgraph-gateway',1,'langgraph.safe_action',"
                        + "'space-langgraph','DENY',1)");
                statement.executeUpdate("INSERT INTO mission_specs VALUES "
                        + "('mission-langgraph','org-langgraph-gateway','space-langgraph',"
                        + "'policy-langgraph',1,'LangGraph gateway mission','[]','[]','CONFIRMED',1,1,0,1,1)");
                statement.executeUpdate("INSERT INTO plan_versions VALUES "
                        + "('mission-langgraph',1,'TEMPLATE','[]',1)");
                statement.executeUpdate("INSERT INTO control_plane_runs("
                        + "run_id,organization_id,mission_id,plan_version,idempotency_key,status,"
                        + "submitted_at,updated_at,organization_version_id) VALUES "
                        + "('run-langgraph-gateway','org-langgraph-gateway','mission-langgraph',1,"
                        + "'langgraph-gateway-key','RUNNING',1,1,NULL)");
                statement.executeUpdate("INSERT INTO run_nodes VALUES "
                        + "('run-langgraph-gateway','node-langgraph-gateway','RUNNING',1,1)");
                for (String instance : List.of(PARENT.value(), CHILD.value(), LEAF.value())) {
                    statement.executeUpdate("INSERT INTO agent_instances VALUES "
                            + "('" + instance + "','run-langgraph-gateway','node-langgraph-gateway',"
                            + "'profile-langgraph','executor-langgraph','RUNNING',1,1)");
                }
            }
            return null;
        });
    }
}
