package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLeaseStatus;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.mission.MissionSpec;
import com.ouisani.aios.core.controlplane.domain.mission.PlanNode;
import com.ouisani.aios.core.controlplane.domain.mission.PlanSource;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyBinding;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Persistence and fail-closed tests for P2-02 delegation chains. */
class DelegationLeaseServiceTest {

    private static final StableId ORG = new StableId("org-p2-02");
    private static final StableId ROLE = new StableId("role-p2-02");
    private static final StableId PROFILE = new StableId("profile-p2-02");
    private static final StableId EXECUTOR = new StableId("executor-p2-02");
    private static final StableId CAPABILITY = new StableId("cap-p2-02");
    private static final StableId SPACE = new StableId("space-p2-02");
    private static final StableId POLICY = new StableId("policy-p2-02");
    private static final StableId BINDING = new StableId("binding-p2-02");
    private static final StableId MISSION = new StableId("mission-p2-02");
    private static final StableId NODE_PARENT = new StableId("node-p2-02-parent");
    private static final StableId NODE_CHILD = new StableId("node-p2-02-child");
    private static final StableId PARENT_AGENT = new StableId("agent-p2-02-parent");
    private static final StableId CHILD_AGENT = new StableId("agent-p2-02-child");
    private static final Instant START = Instant.parse("2026-02-02T00:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void legalChildIsPersistentAndActionGateConsumesCompleteChainOnce() throws Exception {
        Fixture fixture = fixture();
        DelegationLeaseService service = new DelegationLeaseService(fixture.database, fixture.clock);
        DelegationLeaseService.ServiceResult<?> root = service.issueRoot(rootRequest(
                "delegation-p2-02-root", 4, START.plusSeconds(600)));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, root.outcome());
        DelegationLeaseService.ServiceResult<?> child = service.issueChild(childRequest(
                "delegation-p2-02-child", "delegation-p2-02-root", Set.of("read"),
                scope("path:reports"), DelegationBudget.of(1), START.plusSeconds(300)));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, child.outcome());

        DelegationLeaseService.ActionContext action = actionContext("delegation-p2-02-child", "read",
                scope("path:reports"));
        DelegationLeaseService.ValidationResult valid = service.validateAction(action);
        assertTrue(valid.allowed(), valid.reasonCode());
        assertEquals(List.of(new StableId("delegation-p2-02-root"),
                new StableId("delegation-p2-02-child")), valid.chain().delegationIds());

        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = readTool(calls);
        ToolInput input = () -> "{\"path\":\"reports\"}";
        ActionEnvelope envelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-p2-02", fixture.run.runId().value(), "trace-p2-02",
                PARENT_AGENT.value(), CHILD_AGENT.value(), "delegation-p2-02-child",
                NODE_CHILD.value(), 1, tool.name(), "read", "reports", input.toJson());
        GovernedToolExecutor executor = new GovernedToolExecutor(ActionGate.instance(), service);

        GovernedToolExecutor.ExecutionResult first = executor.execute(envelope, tool, input,
                new ToolContext(PARENT_AGENT.value(), null, tempDir.toString()),
                new PermissionChecker(), action);
        GovernedToolExecutor.ExecutionResult duplicate = executor.execute(envelope, tool, input,
                new ToolContext(PARENT_AGENT.value(), null, tempDir.toString()),
                new PermissionChecker(), action);

        assertTrue(first.success());
        assertTrue(duplicate.duplicate());
        assertEquals(1, calls.get());
        assertNotNull(first.gateResult().delegationChain());
        assertEquals("delegation-p2-02-root>delegation-p2-02-child",
                first.gateResult().delegationChain().compact());
        assertEquals(DelegationLeaseStatus.ACTIVE,
                service.find(new StableId("delegation-p2-02-root")).orElseThrow().status());

        // A different action identity cannot spend the exhausted child budget.
        ActionEnvelope secondAction = ActionEnvelope.forTool(
                ORG.value(), "workflow-p2-02", fixture.run.runId().value(), "trace-p2-02-2",
                PARENT_AGENT.value(), CHILD_AGENT.value(), "delegation-p2-02-child",
                NODE_CHILD.value(), 2, tool.name(), "read", "reports", input.toJson());
        GovernedToolExecutor.ExecutionResult exhausted = executor.execute(secondAction, tool, input,
                new ToolContext(PARENT_AGENT.value(), null, tempDir.toString()),
                new PermissionChecker(), action);
        assertFalse(exhausted.success());
        assertEquals("delegation_budget_exhausted", exhausted.errorCode());
        assertEquals(1, calls.get());
    }

    @Test
    void capabilityResourceBudgetAndTtlExpansionAreDeniedBeforeAnyExecution() {
        Fixture fixture = fixture();
        DelegationLeaseService service = new DelegationLeaseService(fixture.database, fixture.clock);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueRoot(rootRequest("delegation-negative-root", 2, START.plusSeconds(600))).outcome());

        assertEquals("DELEGATION_CAPABILITY_EXPANSION", service.issueChild(childRequest(
                "delegation-negative-cap", "delegation-negative-root", Set.of("write"),
                scope("path:reports"), DelegationBudget.of(1), START.plusSeconds(300))).reasonCode());
        assertEquals("DELEGATION_RESOURCE_SCOPE_EXPANSION", service.issueChild(childRequest(
                "delegation-negative-space", "delegation-negative-root", Set.of("read"),
                scope("path:secrets"), DelegationBudget.of(1), START.plusSeconds(300))).reasonCode());
        assertEquals("DELEGATION_BUDGET_EXCEEDED", service.issueChild(childRequest(
                "delegation-negative-budget", "delegation-negative-root", Set.of("read"),
                scope("path:reports"), DelegationBudget.of(3), START.plusSeconds(300))).reasonCode());
        assertEquals("DELEGATION_TTL_OUTSIDE_PARENT", service.issueChild(childRequest(
                "delegation-negative-ttl", "delegation-negative-root", Set.of("read"),
                scope("path:reports"), DelegationBudget.of(1), START.plusSeconds(601))).reasonCode());

        DelegationLeaseService.ValidationResult crossRun = service.validateAction(
                new DelegationLeaseService.ActionContext(new StableId("wrong-org"),
                        new StableId("wrong-run"), CHILD_AGENT,
                        new StableId("delegation-negative-root"), "read", scope("path:reports")));
        assertFalse(crossRun.allowed());
        assertEquals("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH", crossRun.reasonCode());

        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueChild(childRequest("delegation-negative-action", "delegation-negative-root",
                        Set.of("read"), scope("path:reports"), DelegationBudget.of(1),
                        START.plusSeconds(300))).outcome());
        AtomicInteger calls = new AtomicInteger();
        Tool<ToolInput> tool = readTool(calls);
        ToolInput input = () -> "{\"path\":\"reports\"}";
        ActionEnvelope envelope = ActionEnvelope.forTool(
                ORG.value(), "workflow-p2-02-negative", fixture.run.runId().value(), "trace-p2-02-negative",
                PARENT_AGENT.value(), CHILD_AGENT.value(), "delegation-negative-action",
                NODE_CHILD.value(), 1, tool.name(), "read", "reports", input.toJson());
        GovernedToolExecutor.ExecutionResult denied = new GovernedToolExecutor(
                ActionGate.instance(), service).execute(envelope, tool, input,
                new ToolContext(PARENT_AGENT.value(), null, tempDir.toString()),
                new PermissionChecker(), new DelegationLeaseService.ActionContext(
                        ORG, fixture.run.runId(), PARENT_AGENT,
                        new StableId("delegation-negative-action"), "write", scope("path:reports")));
        assertFalse(denied.success());
        assertEquals("delegation_capability_missing", denied.errorCode());
        assertEquals(0, calls.get(), "invalid delegation context must not reach the tool leaf");
    }

    @Test
    void parentRevokeAndExpiryInvalidateDescendants() {
        Fixture fixture = fixture();
        DelegationLeaseService service = new DelegationLeaseService(fixture.database, fixture.clock);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueRoot(rootRequest("delegation-revoke-root", 3, START.plusSeconds(300))).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueChild(childRequest("delegation-revoke-child", "delegation-revoke-root",
                        Set.of("read"), scope("path:reports"), DelegationBudget.of(1),
                        START.plusSeconds(200))).outcome());
        assertEquals(DelegationLeaseService.Outcome.REVOKED,
                service.revoke(new StableId("delegation-revoke-root"), 0, "operator_cancelled").outcome());
        DelegationLeaseService.ValidationResult revoked = service.validateAction(actionContext(
                "delegation-revoke-child", "read", scope("path:reports")));
        assertFalse(revoked.allowed());
        assertEquals("DELEGATION_REVOKED", revoked.reasonCode());
        assertEquals(DelegationLeaseStatus.REVOKED,
                service.find(new StableId("delegation-revoke-child")).orElseThrow().status());

        DelegationLeaseService.ServiceResult<?> expiryRoot = service.issueRoot(rootRequest(
                "delegation-expiry-root", 2, START.plusSeconds(2)));
        assertEquals(DelegationLeaseService.Outcome.ISSUED, expiryRoot.outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueChild(childRequest("delegation-expiry-child", "delegation-expiry-root",
                        Set.of("read"), scope("path:reports"), DelegationBudget.of(1),
                        START.plusSeconds(1))).outcome());
        fixture.clock.advanceSeconds(3);
        DelegationLeaseService.ValidationResult expired = service.validateAction(actionContext(
                "delegation-expiry-child", "read", scope("path:reports")));
        assertFalse(expired.allowed());
        assertEquals("DELEGATION_EXPIRED", expired.reasonCode());
    }

    @Test
    void cycleAndMissingParentAreDeniedAndRestartRevokesRestoredLeases() throws Exception {
        Fixture fixture = fixture();
        DelegationLeaseService service = new DelegationLeaseService(fixture.database, fixture.clock);
        assertEquals("DELEGATION_PARENT_NOT_FOUND", service.issueChild(childRequest(
                "delegation-missing-parent-child", "delegation-missing-parent", Set.of("read"),
                scope("path:reports"), DelegationBudget.of(1), START.plusSeconds(100))).reasonCode());

        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueRoot(rootRequest("delegation-cycle-root", 3, START.plusSeconds(300))).outcome());
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueChild(childRequest("delegation-cycle-child", "delegation-cycle-root",
                        Set.of("read"), scope("path:reports"), DelegationBudget.of(1),
                        START.plusSeconds(200))).outcome());
        SqliteTransaction.execute(fixture.database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE delegation_leases SET parent_delegation_id = ? WHERE delegation_id = ?")) {
                statement.setString(1, "delegation-cycle-child");
                statement.setString(2, "delegation-cycle-root");
                statement.executeUpdate();
            }
            return null;
        });
        DelegationLeaseService.ValidationResult cycle = service.validateAction(actionContext(
                "delegation-cycle-child", "read", scope("path:reports")));
        assertFalse(cycle.allowed());
        assertEquals("DELEGATION_CHAIN_CYCLE", cycle.reasonCode());

        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                service.issueRoot(rootRequest("delegation-restart-root", 1, START.plusSeconds(300))).outcome());
        DelegationLeaseService restarted = new DelegationLeaseService(fixture.database, fixture.clock);
        DelegationLeaseService.ValidationResult restored = restarted.validateAction(new DelegationLeaseService.ActionContext(
                ORG, fixture.run.runId(), PARENT_AGENT, new StableId("delegation-restart-root"),
                "read", scope("path:reports")));
        assertFalse(restored.allowed());
        assertEquals("DELEGATION_REVOKED", restored.reasonCode());
        assertEquals("PROCESS_RESTART_REQUIRES_REISSUE",
                restarted.find(new StableId("delegation-restart-root")).orElseThrow().reason());
    }

    private DelegationLeaseService.RootRequest rootRequest(String delegationId,
                                                           long budget,
                                                           Instant expiresAt) {
        return new DelegationLeaseService.RootRequest(new StableId(delegationId), ORG,
                currentRun.runId(), null, PARENT_AGENT, CHILD_AGENT, Set.of("read"),
                scope("path:reports", "path:readme"), DelegationBudget.of(budget),
                START, expiresAt, "p2-02-test-root");
    }

    private DelegationLeaseService.ChildRequest childRequest(String delegationId,
                                                             String parent,
                                                             Set<String> capabilities,
                                                             DelegationResourceScope scope,
                                                             DelegationBudget budget,
                                                             Instant expiresAt) {
        return new DelegationLeaseService.ChildRequest(new StableId(delegationId), ORG,
                currentRun.runId(), new StableId(parent), CHILD_AGENT, PARENT_AGENT,
                capabilities, scope, budget, START, expiresAt, "p2-02-test-child");
    }

    private DelegationLeaseService.ActionContext actionContext(String delegationId,
                                                               String capability,
                                                               DelegationResourceScope scope) {
        return new DelegationLeaseService.ActionContext(ORG, currentRun.runId(),
                PARENT_AGENT, new StableId(delegationId), capability, scope);
    }

    private static DelegationResourceScope scope(String... grants) {
        return new DelegationResourceScope(new ResourceSpaceRef(SPACE), Set.of(grants));
    }

    private Tool<ToolInput> readTool(AtomicInteger calls) {
        return new Tool<>() {
            @Override public String name() { return "p2_02_read"; }
            @Override public String description() { return "P2-02 test read"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                calls.incrementAndGet();
                return ToolOutput.ok("read-ok");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("p2-02.sqlite3")));
        MutableClock clock = new MutableClock(START);
        RecordingPublisher publisher = new RecordingPublisher();
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR, "fake-adapter",
                SchemaVersion.V1_0, GovernanceLevel.MANAGED, List.of(capability()), "register-p2-02"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR, 10,
                ExecutorStatus.AVAILABLE, "ready"));
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        organizations.createOrganization(new Organization(ORG, "P2-02 Org", OrganizationStatus.ACTIVE));
        organizations.createRole(new RoleDefinition(ROLE, ORG, "Reader", "read role",
                List.of(requirement())));
        organizations.createProfile(new AgentProfile(PROFILE, ORG, ROLE, "Reader profile",
                "test", "test", true));
        organizations.createAssignment(new ExecutorAssignment(new StableId("assignment-p2-02"),
                ORG, PROFILE, EXECUTOR, 0, START.minusSeconds(1), START.plusSeconds(3600)));
        try {
            Files.createDirectories(tempDir.resolve("resource"));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        resources.createResourceSpace(new ResourceSpace(SPACE, ORG, "file",
                tempDir.resolve("resource").toString(), false, true, List.of(), null, "test"));
        resources.createPolicySet(new PolicySet(new PolicySetRef(POLICY, 1), ORG,
                Set.of("read"), Set.of(SPACE)));
        resources.bindPolicy(new PolicyBinding(BINDING, ORG, new PolicySetRef(POLICY, 1), null, null));
        MissionApplicationService missions = new MissionApplicationService(
                database, organizations, resources, publisher, clock);
        missions.createMission(new MissionSpec(MISSION, ORG, SPACE, new PolicySetRef(POLICY, 1),
                "delegation test", List.of("report"), List.of("read")));
        missions.publishPlan(new PlanVersion(MISSION, 1, PlanSource.TEMPLATE,
                List.of(new PlanNode(NODE_PARENT, "parent", "parent", List.of()),
                        new PlanNode(NODE_CHILD, "child", "child", List.of(NODE_PARENT)))));
        missions.confirmPlan(MISSION, 1);
        RunRecord run = missions.startRun(new MissionApplicationService.StartRunRequest(
                MISSION, 1, "p2-02-start")).value();
        missions.recordAgentInstance(NODE_PARENT, new AgentInstanceRef(PARENT_AGENT, run.runId(),
                PROFILE, ROLE, EXECUTOR, null), "CREATED");
        missions.recordAgentInstance(NODE_CHILD, new AgentInstanceRef(CHILD_AGENT, run.runId(),
                PROFILE, ROLE, EXECUTOR, PARENT_AGENT), "CREATED");
        currentRun = run;
        return new Fixture(database, run, clock);
    }

    private CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY, "read", SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private CapabilityRequirement requirement() {
        return new CapabilityRequirement(CAPABILITY, SchemaVersion.V1_0,
                Set.of("read"), GovernanceLevel.MANAGED);
    }

    private RunRecord currentRun;

    private record Fixture(SqliteConnectionFactory database, RunRecord run, MutableClock clock) {
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) { this.current = current; }

        void advanceSeconds(long seconds) { current = current.plusSeconds(seconds); }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }

    private static final class RecordingPublisher implements DomainEventPublisher {
        @Override public PublishResult publish(ControlPlaneEvent event) {
            return new PublishResult(Outcome.PUBLISHED, event.envelope().eventId(), "recorded");
        }
    }
}
