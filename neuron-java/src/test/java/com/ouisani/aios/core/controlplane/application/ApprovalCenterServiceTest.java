package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalCenterServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final StableId ORG = new StableId("org-center");
    private static final StableId OTHER_ORG = new StableId("org-center-other");
    private static final StableId RUN = new StableId("run-center");
    private static final StableId OTHER_RUN = new StableId("run-center-other");
    private static final StableId AGENT = new StableId("agent-instance-center");
    private static final StableId OTHER_AGENT = new StableId("agent-instance-center-other");
    private static final StableId DELEGATION = new StableId("delegation-center");
    private static final PolicySetRef POLICY = new PolicySetRef(new StableId("policy-center"), 1);
    private static final ResourceSpaceRef SPACE = new ResourceSpaceRef(new StableId("space-center"));

    @TempDir
    Path tempDir;

    @Test
    void persistsFullApprovalCenterFieldsAndTransitionEvidence() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand command = request("center-fields", RiskLevel.HIGH,
                "operator-requester", "reviewer", "sha256:center-fields");

        assertEquals(ApprovalService.Outcome.CREATED, service.request(command).outcome());
        ApprovalService.RequestCommand changedSummary = new ApprovalService.RequestCommand(
                command.decisionId(), command.organizationId(), command.runId(), command.agentInstanceId(),
                command.actionId(), command.actionDigest(), "different bounded summary", command.risk(),
                command.delegationId(), command.policySet(), command.ruleId(), command.capability(),
                command.resourceSpace(), command.ttl(), command.identityChain(), command.resourceTarget(),
                command.requester(), command.requiredApproverRole());
        assertEquals(ApprovalService.Outcome.REJECTED, service.request(changedSummary).outcome());
        var saved = service.findRequest(command.decisionId()).orElseThrow();
        assertEquals("org>profile>agent>operator", saved.identityChain());
        assertEquals("workspace/docs/report.txt", saved.resourceTarget());
        assertEquals("operator-requester", saved.requester());
        assertEquals("reviewer", saved.requiredApproverRole());
        assertEquals(POLICY, saved.policyVersion());
        assertEquals(1L, count(database, "SELECT count(*) FROM evidence_records"));
        assertEquals(1L, count(database, "SELECT count(*) FROM timeline_events WHERE run_id = 'run-center'"));
        assertEquals(1L, count(database, "SELECT count(*) FROM transactional_outbox"));
    }

    @Test
    void highRiskRequesterCannotApproveAndWrongRoleCannotApprove() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand self = request("center-self", RiskLevel.HIGH,
                "operator-requester", "reviewer", "sha256:center-self");
        service.request(self);

        var selfDecision = service.decide(new ApprovalService.DecisionCommand(self.decisionId(), ORG,
                RUN, AGENT, self.actionDigest(), "ALLOW_ONCE", null, true,
                "operator-requester", "reviewer"));
        assertEquals(ApprovalService.Outcome.DENIED, selfDecision.outcome());
        assertEquals("SEPARATION_OF_DUTIES", selfDecision.reasonCode());
        assertEquals("DENY", service.findDecision(self.decisionId()).orElseThrow().effect().name());

        ApprovalService.RequestCommand role = request("center-role", RiskLevel.HIGH,
                "different-requester", "reviewer", "sha256:center-role");
        service.request(role);
        var roleDecision = service.decide(new ApprovalService.DecisionCommand(role.decisionId(), ORG,
                RUN, AGENT, role.actionDigest(), "ALLOW_ONCE", null, true,
                "security-operator", "viewer"));
        assertEquals(ApprovalService.Outcome.DENIED, roleDecision.outcome());
        assertEquals("APPROVER_ROLE_NOT_AUTHORIZED", roleDecision.reasonCode());
    }

    @Test
    void allowOnceRequiresExactDigestIdentityAndIsConsumedOnce() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand command = request("center-consume", RiskLevel.HIGH,
                "operator-requester", "reviewer", "sha256:center-consume");
        service.request(command);
        assertEquals(ApprovalService.Outcome.ALLOWED_ONCE,
                service.decide(new ApprovalService.DecisionCommand(command.decisionId(), ORG, RUN,
                        AGENT, command.actionDigest(), "ALLOW_ONCE", null, true,
                        "security-operator", "reviewer")).outcome());

        assertEquals("APPROVAL_BINDING_MISMATCH", service.consume(consume(command,
                command.actionDigest(), "changed-identity", command.resourceTarget(), true)).reasonCode());
        assertEquals("APPROVAL_BINDING_MISMATCH", service.consume(consume(command,
                command.actionDigest(), command.identityChain(), command.resourceTarget(), true,
                "changed parameter summary")).reasonCode());
        assertEquals(PolicyDecisionRepository.ConsumeOutcome.ALLOWED,
                service.consume(consume(command, command.actionDigest(), command.identityChain(),
                        command.resourceTarget(), true)).outcome());
        assertEquals("APPROVAL_ALREADY_CONSUMED", service.consume(consume(command,
                command.actionDigest(), command.identityChain(), command.resourceTarget(), true)).reasonCode());
        assertEquals(6L, count(database, "SELECT count(*) FROM evidence_records"));
        assertEquals(6L, count(database, "SELECT count(*) FROM timeline_events WHERE run_id = 'run-center'"));
    }

    @Test
    void revokeRestartAndDisconnectedConsumerAreFailClosed() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand revoked = request("center-revoke", RiskLevel.HIGH,
                "operator-requester", "reviewer", "sha256:center-revoke");
        service.request(revoked);
        assertEquals(ApprovalService.Outcome.REVOKED, service.revoke(new ApprovalService.RevocationCommand(
                revoked.decisionId(), ORG, RUN, "security-operator", "OPERATOR_REVOKED")).outcome());
        assertEquals(ApprovalStatus.REVOKED, service.findRequest(revoked.decisionId()).orElseThrow().status());
        assertEquals("APPROVAL_REVOKED", service.consume(consume(revoked, revoked.actionDigest(),
                revoked.identityChain(), revoked.resourceTarget(), true)).reasonCode());

        ApprovalService.RequestCommand restartGrant = request("center-restart", RiskLevel.HIGH,
                "operator-requester", "reviewer", "sha256:center-restart");
        service.request(restartGrant);
        service.decide(new ApprovalService.DecisionCommand(restartGrant.decisionId(), ORG, RUN, AGENT,
                restartGrant.actionDigest(), "ALLOW_ONCE", null, true, "security-operator", "reviewer"));
        ApprovalService restarted = service(database, NOW);
        assertEquals(ApprovalStatus.REVOKED,
                restarted.findRequest(restartGrant.decisionId()).orElseThrow().status());
        assertEquals("APPROVAL_REVOKED", restarted.consume(consume(restartGrant,
                restartGrant.actionDigest(), restartGrant.identityChain(), restartGrant.resourceTarget(), true))
                .reasonCode());

        ApprovalService.RequestCommand disconnected = request("center-disconnected", RiskLevel.HIGH,
                "operator-requester", "reviewer", "sha256:center-disconnected");
        restarted.request(disconnected);
        var decision = restarted.decide(new ApprovalService.DecisionCommand(disconnected.decisionId(), ORG,
                RUN, AGENT, disconnected.actionDigest(), "ALLOW_ONCE", null, false,
                "security-operator", "reviewer"));
        assertEquals(ApprovalService.Outcome.DENIED, decision.outcome());
        assertEquals("NO_APPROVAL_CONSUMER", decision.reasonCode());
    }

    @Test
    void expiresAndFiltersGloballyWithoutCrossScopeLeakage() {
        SqliteConnectionFactory database = database();
        ApprovalService service = service(database, NOW);
        ApprovalService.RequestCommand expiring = new ApprovalService.RequestCommand(
                new StableId("center-expiring"), ORG, RUN, AGENT, new StableId("action-expiring"),
                "sha256:center-expiring", "bounded", RiskLevel.CRITICAL, DELEGATION, POLICY,
                "rule", "filesystem.write", SPACE, Duration.ofSeconds(10), "org>agent",
                "workspace/out.txt", "operator", "reviewer");
        service.request(expiring);
        ApprovalService.RequestCommand other = request("center-other", RiskLevel.LOW,
                "other-requester", "reviewer", "sha256:center-other");
        service.request(other);

        ApprovalService afterExpiry = service(database, NOW.plusSeconds(11));
        assertEquals(ApprovalStatus.EXPIRED,
                afterExpiry.findRequest(expiring.decisionId()).orElseThrow().status());
        assertTrue(afterExpiry.findRequests(new ApprovalService.ApprovalFilter(ORG, RUN,
                RiskLevel.CRITICAL, ApprovalStatus.EXPIRED)).stream()
                .anyMatch(value -> value.decisionId().equals(expiring.decisionId())));
        assertTrue(afterExpiry.findRequests(new ApprovalService.ApprovalFilter(ORG, RUN,
                RiskLevel.LOW, ApprovalStatus.WAITING)).stream()
                .anyMatch(value -> value.decisionId().equals(other.decisionId())));
        assertFalse(afterExpiry.findRequests(new ApprovalService.ApprovalFilter(OTHER_ORG, OTHER_RUN,
                null, null)).stream().anyMatch(value -> value.organizationId().equals(ORG)));
        assertEquals("APPROVAL_EXPIRED", afterExpiry.consume(consume(expiring,
                expiring.actionDigest(), expiring.identityChain(), expiring.resourceTarget(), true)).reasonCode());
    }

    private ApprovalService service(SqliteConnectionFactory database, Instant now) {
        return new ApprovalService(database, Clock.fixed(now, ZoneOffset.UTC), Duration.ofMinutes(2));
    }

    private ApprovalService.RequestCommand request(String id, RiskLevel risk, String requester,
                                                   String role, String digest) {
        return new ApprovalService.RequestCommand(new StableId(id), ORG, RUN, AGENT,
                new StableId("action-" + id), digest, "bounded parameter summary", risk,
                DELEGATION, POLICY, "rule-filesystem", "filesystem.write", SPACE,
                Duration.ofMinutes(2), "org>profile>agent>operator",
                "workspace/docs/report.txt", requester, role);
    }

    private ApprovalService.ConsumeCommand consume(ApprovalService.RequestCommand command,
                                                    String digest, String identityChain,
                                                    String resourceTarget, boolean consumer) {
        return new ApprovalService.ConsumeCommand(command.decisionId(), command.organizationId(),
                command.runId(), command.agentInstanceId(), command.actionId(), digest,
                command.delegationId(), command.policySet(), command.capability(), command.resourceSpace(),
                consumer, identityChain, resourceTarget, command.requester(),
                command.requiredApproverRole(), command.parameterSummary());
    }

    private ApprovalService.ConsumeCommand consume(ApprovalService.RequestCommand command,
                                                    String digest, String identityChain,
                                                    String resourceTarget, boolean consumer,
                                                    String parameterSummary) {
        return new ApprovalService.ConsumeCommand(command.decisionId(), command.organizationId(),
                command.runId(), command.agentInstanceId(), command.actionId(), digest,
                command.delegationId(), command.policySet(), command.capability(), command.resourceSpace(),
                consumer, identityChain, resourceTarget, command.requester(),
                command.requiredApproverRole(), parameterSummary);
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("approval-center.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id, version,
                                              created_at, updated_at)
                    VALUES ('org-center', 'Center', 'ACTIVE', 'policy-center', 0, 0, 0),
                           ('org-center-other', 'Other', 'ACTIVE', NULL, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-center', 'org-center', 'file', '.', 0, 1, '[]', NULL,
                            'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-center', 'org-center', 1, '[\"filesystem.write\"]',
                            '[\"space-center\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-center', 'org-center', 'reviewer', 'review', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-center', 'org-center', 'role-center', 'center', '', 'run', 1,
                            0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal, artifact_contract_json,
                                             acceptance_conditions_json, status, latest_plan_version,
                                             confirmed_plan_version, version, created_at, updated_at)
                    VALUES ('mission-center', 'org-center', 'space-center', 'policy-center', 1,
                            'approval test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-center', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-center', 'org-center', 'mission-center', 1, 'center-a', 'RUNNING', 0, 0),
                           ('run-center-other', 'org-center-other', 'mission-center', 1,
                            'center-b', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-center', 'node-center', 'RUNNING', 0, 0),
                           ('run-center-other', 'node-center-other', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id, agent_profile_id,
                                                executor_id, status, created_at, updated_at)
                    VALUES ('agent-instance-center', 'run-center', 'node-center', 'profile-center',
                            NULL, 'RUNNING', 0, 0),
                           ('agent-instance-center-other', 'run-center-other', 'node-center-other',
                            'profile-center', NULL, 'RUNNING', 0, 0)
                    """);
            return null;
        });
        return database;
    }

    private static long count(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }
}
