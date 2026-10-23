package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 3: reauthorized read-only continuation receives a fresh lease fact only. */
class RunResumeLeaseServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-26T04:00:00Z");
    private static final StableId ORG = new StableId("org-resume-lease");
    private static final StableId RUN = new StableId("run-resume-lease");
    private static final StableId NODE = new StableId("node-resume-lease");
    private static final StableId OLD_AGENT = new StableId("agent-resume-lease-old");
    private static final StableId DELEGATOR = new StableId("agent-resume-lease-delegator");
    private static final StableId NEW_AGENT = new StableId("agent-resume-lease-new");
    private static final StableId EXECUTOR = new StableId("executor-resume-lease");
    private static final StableId SPACE = new StableId("space-resume-lease");
    private static final ResourceSpaceRef RESOURCE = new ResourceSpaceRef(SPACE);
    private static final PolicySetRef POLICY = new PolicySetRef(
            new StableId("policy-resume-lease"), 1);
    private static final StableId DELEGATION = new StableId("delegation-resume-lease");
    private static final StableId ACTION = new StableId("action-resume-lease");
    private static final String DIGEST = "sha256:resume-lease-read";
    private static final StableId APPROVAL = new StableId("approval-resume-lease");
    private static final StableId AUTHORIZATION = new StableId("resume-authorization-lease");
    private static final StableId RESUME_LEASE = new StableId("resume-lease-1");
    private static final StableId ASSIGNMENT_LEASE = new StableId("assignment-lease-new");
    private static final StableId OLD_ASSIGNMENT_LEASE = new StableId("assignment-lease-old");
    private static final StableId ASSIGNMENT = new StableId("assignment-resume-lease");
    private static final StableId PROFILE = new StableId("profile-resume-lease");
    private static final StableId ROLE = new StableId("role-resume-lease");
    private static final StableId MISSION = new StableId("mission-resume-lease");
    private static final SchemaVersion PROTOCOL = new SchemaVersion(1, 0);

    @TempDir
    Path tempDir;

    @Test
    void issuesFreshLeaseAtomicallyAndRetryIsIdempotent() {
        Fixture fixture = fixture();
        RunResumeLeaseService.IssueCommand command = command(
                RESUME_LEASE, NEW_AGENT, ASSIGNMENT_LEASE, ASSIGNMENT);

        int eventsBefore = fixture.journal.events(ORG, RUN).size();
        RunResumeLeaseService.IssueResult issued = fixture.service.issue(command);
        assertEquals(RunResumeLeaseService.Outcome.ISSUED, issued.outcome());
        assertEquals("INTERRUPTED", fixture.journal.currentStatus(ORG, RUN).orElseThrow(),
                "issuing a lease must not pretend that execution resumed");
        assertTrue(fixture.journal.events(ORG, RUN).stream().anyMatch(event ->
                event.type() == ControlPlaneEvent.Type.RUN_RESUME_LEASE_ISSUED));
        assertEquals(eventsBefore + 1, fixture.journal.events(ORG, RUN).size());

        RunResumeLeaseRepository repository = new RunResumeLeaseRepository(fixture.database);
        RunResumeLease stored = repository.findByAuthorization(ORG, RUN, AUTHORIZATION).orElseThrow();
        assertEquals(NEW_AGENT, stored.agentInstance().agentInstanceId());
        assertEquals(ASSIGNMENT_LEASE, stored.assignmentLease().leaseId());
        assertTrue(stored.checksumMatches());
        assertTrue(stored.activeAt(NOW.plusSeconds(1)));

        RunResumeLeaseService.IssueResult repeated = fixture.service.issue(command);
        assertEquals(RunResumeLeaseService.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(eventsBefore + 1, fixture.journal.events(ORG, RUN).size());
        assertEquals(ApprovalStatus.ALLOWED_ONCE,
                fixture.approvals.findRequest(APPROVAL).orElseThrow().status(),
                "lease issuance does not consume the approval");
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM agent_instances WHERE agent_instance_id = ?",
                NEW_AGENT.value()));
        assertEquals(1, count(fixture.database,
                "SELECT COUNT(*) FROM evidence_records WHERE run_id = ? "
                        + "AND kind = 'RUN_RESUME_LEASE_ISSUED'", RUN.value()));
    }

    @Test
    void oldIdentityReuseAndConflictingSecondLeaseAreRejected() {
        Fixture fixture = fixture();
        RunResumeLeaseService.IssueCommand oldAgent = command(
                new StableId("resume-lease-old-agent"), OLD_AGENT,
                new StableId("assignment-lease-old-agent"), ASSIGNMENT);
        assertEquals("RESUME_OLD_IDENTITY_REUSED",
                fixture.service.issue(oldAgent).reasonCode());

        RunResumeLeaseService.IssueCommand oldLease = command(
                new StableId("resume-lease-old-lease"), new StableId("agent-resume-lease-old-2"),
                OLD_ASSIGNMENT_LEASE, ASSIGNMENT);
        assertEquals("RESUME_OLD_IDENTITY_REUSED",
                fixture.service.issue(oldLease).reasonCode());

        RunResumeLeaseService.IssueCommand issued = command(
                RESUME_LEASE, NEW_AGENT, ASSIGNMENT_LEASE, ASSIGNMENT);
        assertEquals(RunResumeLeaseService.Outcome.ISSUED, fixture.service.issue(issued).outcome());

        RunResumeLeaseService.IssueCommand differentLeaseForSameAuthorization = command(
                new StableId("resume-lease-other"), new StableId("agent-resume-lease-other"),
                new StableId("assignment-lease-other"), ASSIGNMENT);
        assertEquals("RESUME_LEASE_CONFLICT",
                fixture.service.issue(differentLeaseForSameAuthorization).reasonCode());
    }

    @Test
    void unavailableExecutorAndCrossOrganizationAssignmentFailClosed() {
        Fixture fixture = fixture();
        fixture.registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                EXECUTOR, 2, ExecutorStatus.OFFLINE, "test_offline"));
        assertEquals("RESUME_EXECUTOR_NOT_ASSIGNABLE",
                fixture.service.issue(command(RESUME_LEASE, NEW_AGENT, ASSIGNMENT_LEASE,
                        ASSIGNMENT)).reasonCode());

        Fixture crossScope = fixture();
        SqliteTransaction.execute(crossScope.database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-other-lease', 'Other', 'ACTIVE', NULL, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_assignments(assignment_id, organization_id,
                                                     agent_profile_id, executor_id, priority,
                                                     valid_from, valid_until, version, created_at, updated_at)
                    VALUES ('assignment-cross-lease', 'org-other-lease', 'profile-resume-lease',
                            'executor-resume-lease', 1, 0, NULL, 0, 0, 0)
                    """);
            return null;
        });
        RunResumeLeaseService.IssueCommand cross = command(
                new StableId("resume-lease-cross"), new StableId("agent-resume-lease-cross"),
                new StableId("assignment-cross-lease"), new StableId("assignment-cross-lease"));
        assertEquals("RESUME_ASSIGNMENT_SCOPE_MISMATCH", crossScope.service.issue(cross).reasonCode());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("resume-lease-" + UUID.randomUUID()
                        + ".sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seed(database);
        Clock clock = fixedClock(NOW);
        DomainEventPublisher publisher = value -> new DomainEventPublisher.PublishResult(
                DomainEventPublisher.Outcome.PUBLISHED, value.envelope().eventId(), "test");
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        registry.register(new ExecutorRegistry.RegistrationRequest(EXECUTOR, "test-http", PROTOCOL,
                GovernanceLevel.MANAGED,
                List.of(new CapabilityDescriptor(new StableId("capability.resume"), "resume",
                        PROTOCOL, Set.of("filesystem.read"), GovernanceLevel.MANAGED)), "resume-reg"));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(EXECUTOR, 1,
                ExecutorStatus.AVAILABLE, "test_ready"));
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_assignments(assignment_id, organization_id,
                                                     agent_profile_id, executor_id, priority,
                                                     valid_from, valid_until, version, created_at, updated_at)
                    VALUES ('assignment-resume-lease', 'org-resume-lease', 'profile-resume-lease',
                            'executor-resume-lease', 1, 0, NULL, 0, 0, 0)
                    """);
            return null;
        });
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        journal.recoverAfterStartup();
        ApprovalService approvals = new ApprovalService(database, clock, Duration.ofMinutes(2));
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, new OrganizationApplicationService(database, registry, publisher, clock), clock);
        approvals.request(new ApprovalService.RequestCommand(APPROVAL, ORG, RUN, OLD_AGENT, ACTION,
                DIGEST, "read result", RiskLevel.LOW, DELEGATION, POLICY, "resume-rule",
                "capability.resume", RESOURCE, Duration.ofMinutes(2), "resume-identity",
                "resource:read", "resume-agent", "operator"));
        approvals.decide(new ApprovalService.DecisionCommand(APPROVAL, ORG, RUN, OLD_AGENT, DIGEST,
                "ALLOW_ONCE", "manual resume authorization", true, "resume-operator", "operator"));
        DelegationLeaseService delegations = new DelegationLeaseService(database, clock);
        delegations.issueRoot(new DelegationLeaseService.RootRequest(DELEGATION, ORG, RUN,
                null, DELEGATOR, OLD_AGENT, Set.of("capability.resume"),
                new DelegationResourceScope(RESOURCE, Set.of("filesystem.read")),
                DelegationBudget.of(1), NOW.minusSeconds(1), NOW.plusSeconds(60), "manual resume"));
        RunResumeAuthorizationService authorizationService = new RunResumeAuthorizationService(
                database, journal, delegations, approvals, resources, clock);
        RunResumeAuthorizationService.AuthorizationResult authorization = authorizationService.authorize(
                new RunResumeAuthorizationService.AuthorizationCommand(AUTHORIZATION, ORG, RUN,
                        new StableId("checkpoint-resume-lease"), NODE, OLD_AGENT, ACTION, DIGEST,
                        DELEGATION, POLICY, "capability.resume", RESOURCE, APPROVAL,
                        "resume-identity", "resource:read", "resume-agent", "operator",
                        "read result", "resume-operator"));
        assertEquals(RunResumeAuthorizationService.Outcome.AUTHORIZED, authorization.outcome());
        RunResumeLeaseService service = new RunResumeLeaseService(database, journal, approvals,
                registry, clock);
        return new Fixture(database, journal, approvals, registry, service);
    }

    private RunResumeLeaseService.IssueCommand command(StableId resumeLeaseId,
                                                        StableId newAgentId,
                                                        StableId newAssignmentLeaseId,
                                                        StableId assignmentId) {
        AgentInstanceRef instance = new AgentInstanceRef(newAgentId, RUN, PROFILE, ROLE, EXECUTOR);
        AssignmentLease assignmentLease = new AssignmentLease(newAssignmentLeaseId, assignmentId,
                RUN, NOW, NOW.plusSeconds(30), null);
        return new RunResumeLeaseService.IssueCommand(resumeLeaseId, AUTHORIZATION, ORG, RUN,
                new StableId("checkpoint-resume-lease"), NODE, OLD_AGENT, OLD_ASSIGNMENT_LEASE,
                APPROVAL, instance, assignmentLease, NOW);
    }

    private void seed(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-resume-lease', 'Resume Lease', 'ACTIVE', 'policy-resume-lease', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-resume-lease', 'org-resume-lease', 'file', '.', 0, 1,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-resume-lease', 'org-resume-lease', 1,
                            '[\"filesystem.read\"]', '[\"space-resume-lease\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-resume-lease', 'org-resume-lease', 'resume', 'test', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-resume-lease', 'org-resume-lease', 'role-resume-lease',
                            'resume', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-resume-lease', 'org-resume-lease', 'space-resume-lease',
                            'policy-resume-lease', 1, 'resume lease test', '{}', '[]', 'CONFIRMED',
                            1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-resume-lease', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-resume-lease', 'org-resume-lease', 'mission-resume-lease', 1,
                            'resume-lease', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-resume-lease', 'node-resume-lease', 'SUCCEEDED', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES ('agent-resume-lease-old', 'run-resume-lease', 'node-resume-lease',
                            'profile-resume-lease', NULL, 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES ('agent-resume-lease-delegator', 'run-resume-lease', 'node-resume-lease',
                            'profile-resume-lease', NULL, 'RUNNING', 0, 0)
                    """);
            return null;
        });
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                new StableId("run-progress-resume-lease"), ControlPlaneEvent.Type.RUN_PROGRESS, 1,
                NOW, "run:resume-lease", new EventPayload.Data("run.progress", Map.of(
                "phase", "RUNNING")), ORG, null, null, OLD_AGENT, SPACE, MISSION, RUN, NODE,
                POLICY.policySetId());
        EvidenceRecord evidence = new EvidenceRecord(new StableId("evidence-resume-lease-read"),
                ORG, RUN, null, null, null, null, null, ACTION, null, null, "NODE_RESULT",
                "read result retained", NOW, EvidenceStatus.EVIDENCE_GAP, "ROUTE_SOURCE_UNLINKED");
        RunCheckpoint checkpoint = RunCheckpoint.forNodeOutcome(
                new StableId("checkpoint-resume-lease"), ORG, RUN, NODE, ACTION, DIGEST,
                "filesystem.read", "SUCCEEDED", "read result retained", NOW);
        assertTrue(journal.append(event, evidence, checkpoint).accepted());
    }

    private static long count(SqliteConnectionFactory database, String sql, String value) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, value);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
    }

    private static Clock fixedClock(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    private record Fixture(SqliteConnectionFactory database, SqliteRunControlJournal journal,
                           ApprovalService approvals, ExecutorRegistry registry,
                           RunResumeLeaseService service) {
    }
}
