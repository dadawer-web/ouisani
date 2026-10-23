package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 3: manual continuation must be an explicit, durable reauthorization gate. */
class RunResumeAuthorizationServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-26T04:00:00Z");
    private static final StableId ORG = new StableId("org-resume-auth");
    private static final StableId RUN = new StableId("run-resume-auth");
    private static final StableId NODE = new StableId("node-resume-auth");
    private static final StableId AGENT = new StableId("agent-resume-auth");
    private static final StableId DELEGATOR = new StableId("agent-resume-delegator");
    private static final StableId SPACE = new StableId("space-resume-auth");
    private static final ResourceSpaceRef RESOURCE = new ResourceSpaceRef(SPACE);
    private static final PolicySetRef POLICY = new PolicySetRef(
            new StableId("policy-resume-auth"), 1);
    private static final StableId DELEGATION = new StableId("delegation-resume-auth");
    private static final StableId ACTION = new StableId("action-resume-auth");
    private static final String DIGEST = "sha256:resume-read-digest";
    private static final StableId APPROVAL = new StableId("approval-resume-auth");

    @TempDir
    Path tempDir;

    @Test
    void onlyInterruptedReadCheckpointWithFreshBindingsCanBeAuthorizedAndRetryIsIdempotent() {
        Fixture fixture = fixture();
        RunResumeAuthorizationService.AuthorizationCommand command = command(
                new StableId("resume-authorization-1"), APPROVAL, ACTION, DIGEST,
                "filesystem.read", "resume-identity", "resource:read", "resume-agent",
                "resume-operator");

        int eventsBefore = fixture.journal.events(ORG, RUN).size();
        RunResumeAuthorizationService.AuthorizationResult authorized = fixture.service.authorize(command);
        assertEquals(RunResumeAuthorizationService.Outcome.AUTHORIZED, authorized.outcome());
        assertEquals("INTERRUPTED", fixture.journal.currentStatus(ORG, RUN).orElseThrow());
        assertTrue(fixture.journal.events(ORG, RUN).stream().anyMatch(event ->
                        event.type() == ControlPlaneEvent.Type.RUN_RESUME_AUTHORIZED
                        && event.payload().kind().equals("run.resume.authorized")));
        int eventsAfterAuthorization = fixture.journal.events(ORG, RUN).size();
        assertEquals(eventsBefore + 1, eventsAfterAuthorization);

        RunResumeAuthorizationService.AuthorizationResult repeated = fixture.service.authorize(command);
        assertEquals(RunResumeAuthorizationService.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(eventsAfterAuthorization, fixture.journal.events(ORG, RUN).size(),
                "authorization retry must not append a second control event");
        assertEquals(ApprovalStatus.ALLOWED_ONCE,
                fixture.approvals.findRequest(APPROVAL).orElseThrow().status(),
                "the gate records authorization but does not consume the one-shot approval");

        RunResumeAuthorizationRepository repository =
                new RunResumeAuthorizationRepository(fixture.database);
        assertTrue(repository.find(ORG, RUN, command.authorizationId()).isPresent());
        long evidence = SqliteTransaction.execute(fixture.database, connection -> count(connection,
                "SELECT COUNT(*) FROM evidence_records WHERE run_id = ? "
                        + "AND kind = 'RUN_RESUME_AUTHORIZATION'", RUN.value()));
        assertEquals(1, evidence);
    }

    @Test
    void sideEffectCheckpointDigestAndCrossOrganizationCannotReceiveResumeAuthorization() {
        Fixture fixture = fixture();
        RunCheckpoint sideEffect = RunCheckpoint.sideEffectRetained(
                new StableId("checkpoint-resume-write"), ORG, RUN, NODE,
                new StableId("action-resume-write"), "sha256:resume-write-digest",
                "filesystem.write", "SUCCEEDED", "write result retained", NOW);
        appendCheckpoint(fixture, sideEffect, "run.progress.write", "SUCCEEDED");

        RunResumeAuthorizationService.AuthorizationResult sideEffectResult = fixture.service.authorize(
                command(new StableId("resume-authorization-write"),
                        new StableId("approval-resume-write"), sideEffect.actionId(),
                        sideEffect.actionDigest(), "filesystem.write", "resume-identity",
                        "resource:write", "resume-agent", "resume-operator"));
        assertEquals(RunResumeAuthorizationService.Outcome.REJECTED, sideEffectResult.outcome());
        assertEquals("RESUME_SIDE_EFFECT_REAUTH_REQUIRED", sideEffectResult.reasonCode());

        RunResumeAuthorizationService.AuthorizationCommand crossOrganization = command(
                new StableId("resume-authorization-cross-org"), APPROVAL, ACTION, DIGEST,
                "filesystem.read", "resume-identity", "resource:read", "resume-agent",
                "resume-operator");
        crossOrganization = new RunResumeAuthorizationService.AuthorizationCommand(
                crossOrganization.authorizationId(), new StableId("org-other"), RUN,
                crossOrganization.checkpointId(), crossOrganization.nodeId(),
                crossOrganization.agentInstanceId(), crossOrganization.actionId(),
                crossOrganization.actionDigest(), crossOrganization.delegationId(),
                crossOrganization.policySet(), crossOrganization.capability(),
                crossOrganization.resourceSpace(), crossOrganization.approvalId(),
                crossOrganization.identityChain(), crossOrganization.resourceTarget(),
                crossOrganization.requester(), crossOrganization.requiredApproverRole(),
                crossOrganization.parameterSummary(), crossOrganization.authorizedBy());
        assertEquals(RunResumeAuthorizationService.Outcome.REJECTED,
                fixture.service.authorize(crossOrganization).outcome());
        assertTrue(new RunResumeAuthorizationRepository(fixture.database)
                .findByApproval(ORG, RUN, APPROVAL).isEmpty(),
                "cross-organization attempts must not create an authorization");
    }

    @Test
    void approvalDigestChangeAndExpiredDelegationAreRejected() {
        Fixture fixture = fixture();
        RunResumeAuthorizationService.AuthorizationCommand wrongDigest = command(
                new StableId("resume-authorization-wrong-digest"), APPROVAL, ACTION,
                "sha256:changed", "filesystem.read", "resume-identity", "resource:read",
                "resume-agent", "resume-operator");
        assertEquals("CHECKPOINT_ACTION_DIGEST_MISMATCH",
                fixture.service.authorize(wrongDigest).reasonCode());

        // A new delegation service invalidates the pre-restart active lease; the old lease is not reused.
        DelegationLeaseService expired = new DelegationLeaseService(fixture.database,
                fixedClock(NOW.plusSeconds(120)));
        // The existing lease is expired at the later clock, while the approval binding itself remains unchanged.
        RunResumeAuthorizationService later = new RunResumeAuthorizationService(fixture.database,
                fixture.journal, expired, fixture.approvals, fixture.resources,
                fixedClock(NOW.plusSeconds(120)));
        assertEquals("DELEGATION_REVOKED", later.authorize(command(
                new StableId("resume-authorization-expired-delegation"), APPROVAL, ACTION, DIGEST,
                "filesystem.read", "resume-identity", "resource:read", "resume-agent",
                "resume-operator")).reasonCode());
    }

    private Fixture fixture() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("resume-authorization.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        seed(database);
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        RunCheckpoint checkpoint = RunCheckpoint.forNodeOutcome(
                new StableId("checkpoint-resume-read"), ORG, RUN, NODE, ACTION, DIGEST,
                "filesystem.read", "SUCCEEDED", "read result retained", NOW);
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0, new StableId("run-progress-resume-read"),
                ControlPlaneEvent.Type.RUN_PROGRESS, 1, NOW, "run:resume-auth",
                new EventPayload.Data("run.progress", Map.of("phase", "RUNNING")),
                ORG, null, null, AGENT, SPACE, new StableId("mission-resume-auth"), RUN,
                NODE, POLICY.policySetId());
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-read"), ORG, RUN, null, null, null, null, null,
                ACTION, null, null, "NODE_RESULT", "read result retained", NOW,
                EvidenceStatus.EVIDENCE_GAP, "ROUTE_SOURCE_UNLINKED", null);
        assertTrue(journal.append(event, evidence, checkpoint).accepted());
        journal.recoverAfterStartup();

        Clock clock = fixedClock(NOW);
        DomainEventPublisher publisher = value -> new DomainEventPublisher.PublishResult(
                DomainEventPublisher.Outcome.PUBLISHED, value.envelope().eventId(), "test");
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        OrganizationApplicationService organizations = new OrganizationApplicationService(
                database, registry, publisher, clock);
        ResourceSpaceApplicationService resources = new ResourceSpaceApplicationService(
                database, organizations, clock);
        ApprovalService approvals = new ApprovalService(database, clock, Duration.ofMinutes(2));
        approvals.request(new ApprovalService.RequestCommand(APPROVAL, ORG, RUN, AGENT, ACTION,
                DIGEST, "read result", RiskLevel.LOW, DELEGATION, POLICY, "resume-rule",
                "capability.resume", RESOURCE, Duration.ofMinutes(2), "resume-identity",
                "resource:read", "resume-agent", "operator"));
        approvals.decide(new ApprovalService.DecisionCommand(APPROVAL, ORG, RUN, AGENT, DIGEST,
                "ALLOW_ONCE", "manual resume authorization", true, "resume-operator", "operator"));
        DelegationLeaseService delegations = new DelegationLeaseService(database, clock);
        assertEquals(DelegationLeaseService.Outcome.ISSUED,
                delegations.issueRoot(new DelegationLeaseService.RootRequest(DELEGATION, ORG, RUN,
                        null, DELEGATOR, AGENT, Set.of("capability.resume"),
                        new DelegationResourceScope(RESOURCE, Set.of("filesystem.read")),
                        DelegationBudget.of(1), NOW.minusSeconds(1), NOW.plusSeconds(60),
                        "manual resume")).outcome());
        return new Fixture(database, journal, approvals, resources,
                new RunResumeAuthorizationService(database, journal, delegations, approvals,
                        resources, clock));
    }

    private RunResumeAuthorizationService.AuthorizationCommand command(StableId authorizationId,
                                                                         StableId approvalId,
                                                                         StableId actionId,
                                                                         String digest,
                                                                         String operation,
                                                                         String identity,
                                                                         String target,
                                                                         String requester,
                                                                         String actor) {
        return new RunResumeAuthorizationService.AuthorizationCommand(authorizationId, ORG, RUN,
                new StableId(operation.equals("filesystem.read")
                        ? "checkpoint-resume-read" : "checkpoint-resume-write"), NODE, AGENT,
                actionId, digest, DELEGATION, POLICY, "capability.resume", RESOURCE, approvalId,
                identity, target, requester, "operator", operation.equals("filesystem.read")
                ? "read result" : "write result", actor);
    }

    private void appendCheckpoint(Fixture fixture, RunCheckpoint checkpoint, String kind,
                                  String phase) {
        long sequence = fixture.journal.nextSequence(ORG, RUN);
        EventEnvelope event = new EventEnvelope(SchemaVersion.V1_0,
                new StableId("event-" + checkpoint.checkpointId().value()),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, NOW, "run:" + RUN.value(),
                new EventPayload.Data(kind, Map.of("phase", phase)), ORG, null, null, AGENT,
                SPACE, new StableId("mission-resume-auth"), RUN, NODE, POLICY.policySetId());
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-" + checkpoint.checkpointId().value()), ORG, RUN, null,
                null, null, null, null, checkpoint.actionId(), null, null, "NODE_RESULT",
                "side effect result retained", NOW, EvidenceStatus.EVIDENCE_GAP,
                "SIDE_EFFECT_RETAINED", null);
        assertTrue(fixture.journal.append(event, evidence, checkpoint).accepted());
    }

    private void seed(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-resume-auth', 'Resume Auth', 'ACTIVE', 'policy-resume-auth', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-resume-auth', 'org-resume-auth', 'file', '.', 0, 1,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-resume-auth', 'org-resume-auth', 1,
                            '[\"filesystem.read\"]', '[\"space-resume-auth\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-resume-auth', 'org-resume-auth', 'resume', 'test', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-resume-auth', 'org-resume-auth', 'role-resume-auth',
                            'resume', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-resume-auth', 'org-resume-auth', 'space-resume-auth',
                            'policy-resume-auth', 1, 'resume test', '{}', '[]', 'CONFIRMED',
                            1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-resume-auth', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-resume-auth', 'org-resume-auth', 'mission-resume-auth', 1,
                            'resume-auth', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-resume-auth', 'node-resume-auth', 'SUCCEEDED', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES ('agent-resume-auth', 'run-resume-auth', 'node-resume-auth',
                            'profile-resume-auth', NULL, 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES ('agent-resume-delegator', 'run-resume-auth', 'node-resume-auth',
                            'profile-resume-auth', NULL, 'RUNNING', 0, 0)
                    """);
            return null;
        });
    }

    private static Clock fixedClock(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    private static long count(Connection connection, String sql, String value) throws Exception {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private record Fixture(SqliteConnectionFactory database, SqliteRunControlJournal journal,
                           ApprovalService approvals, ResourceSpaceApplicationService resources,
                           RunResumeAuthorizationService service) {
    }
}
