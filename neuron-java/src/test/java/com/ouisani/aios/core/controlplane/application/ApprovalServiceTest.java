package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class ApprovalServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final StableId ORG_A = new StableId("org-approval-a");
    private static final StableId ORG_B = new StableId("org-approval-b");
    private static final StableId RUN_A = new StableId("run-approval-a");
    private static final StableId RUN_B = new StableId("run-approval-b");
    private static final StableId AGENT_A = new StableId("agent-instance-approval-a");
    private static final StableId AGENT_B = new StableId("agent-instance-approval-b");
    private static final StableId SPACE = new StableId("space-approval");
    private static final PolicySetRef POLICY = new PolicySetRef(new StableId("policy-approval"), 1);
    private static final ResourceSpaceRef RESOURCE = new ResourceSpaceRef(SPACE);
    private static final StableId DELEGATION = new StableId("delegation-approval");

    @TempDir
    Path tempDir;

    @Test
    void requestIsIdempotentAndSurvivesServiceRestart() {
        SqliteConnectionFactory database = database();
        ApprovalService first = service(database, NOW);
        ApprovalService.RequestCommand request = request("decision-approval-1", RUN_A, AGENT_A,
                "action-1", "sha256:one", Duration.ofMinutes(2));

        ApprovalService.ServiceResult<?> created = first.request(request);
        ApprovalService.ServiceResult<?> repeated = first.request(request);
        ApprovalService restarted = service(database, NOW);
        ApprovalService.ServiceResult<?> afterRestart = restarted.request(request);

        assertEquals(ApprovalService.Outcome.CREATED, created.outcome());
        assertEquals(ApprovalService.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(ApprovalService.Outcome.IDEMPOTENT, afterRestart.outcome());
        assertEquals(ApprovalService.Outcome.DENIED,
                restarted.decide(new ApprovalService.DecisionCommand(
                        new StableId("decision-approval-1"), ORG_A, RUN_A, AGENT_A,
                        "sha256:one", "unknown", null, true)).outcome());
        assertEquals("DENY", restarted.findDecision(new StableId("decision-approval-1"))
                .orElseThrow().effect().name());
    }

    @Test
    void absentConsumerUnknownResponseAndDigestMismatchCannotAllow() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand request = request("decision-approval-2", RUN_A, AGENT_A,
                "action-2", "sha256:two", Duration.ofMinutes(2));
        service.request(request);

        ApprovalService.ServiceResult<?> noConsumer = service.decide(new ApprovalService.DecisionCommand(
                request.decisionId(), ORG_A, RUN_A, AGENT_A, request.actionDigest(),
                "ALLOW_ONCE", null, false));
        assertEquals(ApprovalService.Outcome.DENIED, noConsumer.outcome());
        assertEquals("NO_APPROVAL_CONSUMER", noConsumer.reasonCode());
        assertEquals(PolicyDecisionRepository.ConsumeOutcome.DENIED,
                service.consume(consume(request, "sha256:two", true)).outcome());

        ApprovalService.RequestCommand second = request("decision-approval-3", RUN_A, AGENT_A,
                "action-3", "sha256:three", Duration.ofMinutes(2));
        service.request(second);
        ApprovalService.ServiceResult<?> unknown = service.decide(new ApprovalService.DecisionCommand(
                second.decisionId(), ORG_A, RUN_A, AGENT_A, second.actionDigest(),
                "PROMOTE", null, true));
        assertEquals(ApprovalService.Outcome.DENIED, unknown.outcome());
        assertEquals(PolicyDecisionRepository.ConsumeOutcome.DENIED,
                service.consume(consume(second, "sha256:three", true)).outcome());

        ApprovalService.RequestCommand third = request("decision-approval-4", RUN_A, AGENT_A,
                "action-4", "sha256:four", Duration.ofMinutes(2));
        service.request(third);
        service.decide(new ApprovalService.DecisionCommand(third.decisionId(), ORG_A, RUN_A,
                AGENT_A, third.actionDigest(), "ALLOW_ONCE", null, true));
        assertEquals("APPROVAL_BINDING_MISMATCH",
                service.consume(consume(third, "sha256:changed", true)).reasonCode());
    }

    @Test
    void allowOnceIsBoundToPolicyIdentityAndConsumedExactlyOnce() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand request = request("decision-approval-5", RUN_A, AGENT_A,
                "action-5", "sha256:five", Duration.ofMinutes(2));
        service.request(request);
        assertEquals(ApprovalService.Outcome.ALLOWED_ONCE,
                service.decide(new ApprovalService.DecisionCommand(request.decisionId(), ORG_A, RUN_A,
                        AGENT_A, request.actionDigest(), "ALLOW_ONCE", null, true)).outcome());

        assertEquals(PolicyDecisionRepository.ConsumeOutcome.ALLOWED,
                service.consume(consume(request, request.actionDigest(), true)).outcome());
        assertEquals("APPROVAL_ALREADY_CONSUMED",
                service.consume(consume(request, request.actionDigest(), true)).reasonCode());
        assertEquals("APPROVAL_BINDING_MISMATCH",
                service.consume(new ApprovalService.ConsumeCommand(request.decisionId(), ORG_B, RUN_A,
                        AGENT_A, request.actionId(), request.actionDigest(), DELEGATION, POLICY,
                        "filesystem.read", RESOURCE, true)).reasonCode());
        assertEquals("APPROVAL_BINDING_MISMATCH",
                service.consume(new ApprovalService.ConsumeCommand(request.decisionId(), ORG_A, RUN_B,
                        AGENT_B, request.actionId(), request.actionDigest(), DELEGATION, POLICY,
                        "filesystem.read", RESOURCE, true)).reasonCode());
    }

    @Test
    void expiryIsPersistedAsDenyAndCannotBeRevived() {
        SqliteConnectionFactory database = database();
        ApprovalService beforeExpiry = service(database, NOW);
        ApprovalService.RequestCommand request = request("decision-approval-6", RUN_A, AGENT_A,
                "action-6", "sha256:six", Duration.ofSeconds(30));
        beforeExpiry.request(request);
        ApprovalService afterExpiry = service(database, NOW.plusSeconds(31));

        assertEquals(ApprovalService.Outcome.DENIED,
                afterExpiry.decide(new ApprovalService.DecisionCommand(request.decisionId(), ORG_A,
                        RUN_A, AGENT_A, request.actionDigest(), "ALLOW_ONCE", null, true)).outcome());
        assertEquals("EXPIRED", afterExpiry.findRequest(request.decisionId()).orElseThrow()
                .status().name());
        assertEquals("APPROVAL_EXPIRED",
                afterExpiry.consume(consume(request, request.actionDigest(), true)).reasonCode());
        assertEquals("DENY", afterExpiry.findDecision(request.decisionId()).orElseThrow()
                .effect().name());
    }

    private ApprovalService service(SqliteConnectionFactory database, Instant now) {
        return new ApprovalService(database, Clock.fixed(now, ZoneOffset.UTC), Duration.ofMinutes(1));
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("approval-control-plane.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-approval-a', 'Org A', 'ACTIVE', 'policy-approval', 0, 0, 0),
                           ('org-approval-b', 'Org B', 'ACTIVE', NULL, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-approval', 'org-approval-a', 'file', '.', 1, 0, '[]', NULL,
                            'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-approval', 'org-approval-a', 1, '[\"filesystem.read\"]',
                            '[\"space-approval\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-approval', 'org-approval-a', 'approval', 'test', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-approval', 'org-approval-a', 'role-approval', 'approval',
                            '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-approval', 'org-approval-a', 'space-approval',
                            'policy-approval', 1, 'test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-approval', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-approval-a', 'org-approval-a', 'mission-approval', 1, 'approval-a',
                            'RUNNING', 0, 0),
                           ('run-approval-b', 'org-approval-a', 'mission-approval', 1, 'approval-b',
                            'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-approval-a', 'node-approval', 'RUNNING', 0, 0),
                           ('run-approval-b', 'node-approval', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id, agent_profile_id,
                                                executor_id, status, created_at, updated_at)
                    VALUES ('agent-instance-approval-a', 'run-approval-a', 'node-approval',
                            'profile-approval', NULL, 'RUNNING', 0, 0),
                           ('agent-instance-approval-b', 'run-approval-b', 'node-approval',
                            'profile-approval', NULL, 'RUNNING', 0, 0)
                    """);
            return null;
        });
        return database;
    }

    private ApprovalService.RequestCommand request(String decision, StableId run, StableId agent,
                                                   String action, String digest, Duration ttl) {
        return new ApprovalService.RequestCommand(new StableId(decision), ORG_A, run, agent,
                new StableId(action), digest, "read-only summary", RiskLevel.HIGH, DELEGATION,
                POLICY, "rule-filesystem-read", "filesystem.read", RESOURCE, ttl);
    }

    private ApprovalService.ConsumeCommand consume(ApprovalService.RequestCommand request,
                                                   String digest, boolean consumerPresent) {
        return new ApprovalService.ConsumeCommand(request.decisionId(), request.organizationId(),
                request.runId(), request.agentInstanceId(), request.actionId(), digest, DELEGATION,
                POLICY, "filesystem.read", RESOURCE, consumerPresent);
    }
}
