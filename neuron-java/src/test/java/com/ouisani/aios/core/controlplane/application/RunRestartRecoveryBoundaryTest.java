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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 3 first safety slice: restart facts and stale approvals are durable. */
class RunRestartRecoveryBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-08-26T03:00:00Z");
    private static final StableId ORG = new StableId("org-recovery-boundary");
    private static final StableId RUN = new StableId("run-recovery-boundary");
    private static final StableId AGENT = new StableId("agent-recovery-boundary");
    private static final StableId SPACE = new StableId("space-recovery-boundary");
    private static final PolicySetRef POLICY = new PolicySetRef(
            new StableId("policy-recovery-boundary"), 1);
    private static final ResourceSpaceRef RESOURCE = new ResourceSpaceRef(SPACE);
    private static final StableId DELEGATION = new StableId("delegation-recovery-boundary");

    @TempDir
    Path tempDir;

    @Test
    void restartWritesOneDurableBoundaryAndRevokesPendingApproval() {
        SqliteConnectionFactory database = database();
        ApprovalService beforeRestart = service(database, NOW);
        ApprovalService.RequestCommand waiting = request("decision-recovery-waiting",
                "action-recovery-waiting", "sha256:recovery-waiting");
        ApprovalService.RequestCommand allowed = request("decision-recovery-allowed",
                "action-recovery-allowed", "sha256:recovery-allowed");
        beforeRestart.request(waiting);
        beforeRestart.request(allowed);
        assertEquals(ApprovalService.Outcome.ALLOWED_ONCE,
                beforeRestart.decide(new ApprovalService.DecisionCommand(
                        allowed.decisionId(), ORG, RUN, AGENT, allowed.actionDigest(),
                        "ALLOW_ONCE", null, true)).outcome());

        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        journal.recoverAfterStartup();
        assertEquals("INTERRUPTED", journal.currentStatus(ORG, RUN).orElseThrow());

        List<com.ouisani.aios.core.controlplane.event.EventEnvelope> events = journal.events(ORG, RUN);
        assertTrue(events.stream().anyMatch(event ->
                event.payload().kind().equals("run.recovered")
                        && event.payload().fields().get("phase").equals("INTERRUPTED")));
        int eventCount = events.size();
        journal.recoverAfterStartup();
        assertEquals(eventCount, journal.events(ORG, RUN).size(),
                "repeating startup must not append a second recovery boundary");

        ApprovalService afterRestart = service(database, NOW.plusSeconds(1));
        assertEquals(ApprovalStatus.REVOKED,
                afterRestart.findRequest(waiting.decisionId()).orElseThrow().status());
        assertEquals("RUN_RECOVERED_REAUTH_REQUIRED",
                afterRestart.findRequest(waiting.decisionId()).orElseThrow().revocationReason());
        assertEquals(ApprovalStatus.REVOKED,
                afterRestart.findRequest(allowed.decisionId()).orElseThrow().status());
        assertEquals("APPROVAL_REVOKED",
                afterRestart.consume(new ApprovalService.ConsumeCommand(
                        waiting.decisionId(), ORG, RUN, AGENT, waiting.actionId(),
                        waiting.actionDigest(), DELEGATION, POLICY, "filesystem.write",
                        RESOURCE, true)).reasonCode());

        long recoveryRows = SqliteTransaction.execute(database, connection -> {
            try (var rows = connection.createStatement().executeQuery(
                    "SELECT COUNT(*) FROM run_recovery_boundaries")) {
                rows.next();
                return rows.getLong(1);
            }
        });
        long recoveryEvidence = SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM evidence_records WHERE run_id = ? AND kind = 'RUN_RECOVERY'")) {
                statement.setString(1, RUN.value());
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        });
        assertEquals(1, recoveryRows);
        assertEquals(1, recoveryEvidence);
    }

    private ApprovalService service(SqliteConnectionFactory database, Instant now) {
        return new ApprovalService(database, Clock.fixed(now, ZoneOffset.UTC), Duration.ofMinutes(2));
    }

    private ApprovalService.RequestCommand request(String decisionId, String actionId,
                                                   String digest) {
        return new ApprovalService.RequestCommand(new StableId(decisionId), ORG, RUN, AGENT,
                new StableId(actionId), digest, "controlled write summary", RiskLevel.HIGH,
                DELEGATION, POLICY, "rule-recovery", "filesystem.write", RESOURCE,
                Duration.ofMinutes(2));
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("run-recovery-boundary.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-recovery-boundary', 'Recovery Boundary', 'ACTIVE',
                            'policy-recovery-boundary', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-recovery-boundary', 'org-recovery-boundary', 'file', '.', 0, 1,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-recovery-boundary', 'org-recovery-boundary', 1,
                            '[\"filesystem.write\"]', '[\"space-recovery-boundary\"]',
                            'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-recovery-boundary', 'org-recovery-boundary', 'recovery',
                            'test', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-recovery-boundary', 'org-recovery-boundary',
                            'role-recovery-boundary', 'recovery', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-recovery-boundary', 'org-recovery-boundary',
                            'space-recovery-boundary', 'policy-recovery-boundary', 1,
                            'test restart boundary', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-recovery-boundary', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-recovery-boundary', 'org-recovery-boundary',
                            'mission-recovery-boundary', 1, 'restart-boundary', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-recovery-boundary', 'node-recovery-boundary', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES ('agent-recovery-boundary', 'run-recovery-boundary',
                            'node-recovery-boundary', 'profile-recovery-boundary', NULL,
                            'RUNNING', 0, 0)
                    """);
            return null;
        });
        return database;
    }
}
