package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.LegacyApprovalAdapter;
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

class LegacyApprovalAdapterTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final StableId ORG = new StableId("org-legacy-approval");
    private static final StableId RUN = new StableId("run-legacy-approval");
    private static final StableId AGENT = new StableId("agent-legacy-approval");
    private static final StableId DELEGATION = new StableId("delegation-legacy-approval");
    private static final StableId POLICY = new StableId("policy-legacy-approval");
    private static final StableId SPACE = new StableId("space-legacy-approval");

    @TempDir
    Path tempDir;

    @Test
    void completeBindingIsPersistedAndAllowOnceIsConsumed() {
        ApprovalService service = service();
        LegacyApprovalAdapter adapter = new LegacyApprovalAdapter(service);
        ApprovalService.RequestCommand request = request("decision-legacy-approval", "sha256:legacy");

        assertFalse(adapter.persist(null).accepted());
        assertTrue(adapter.persist(request).accepted());
        assertTrue(adapter.persist(request).accepted(), "duplicate event must be idempotent");

        LegacyApprovalAdapter.DecisionResult allowed = adapter.decide(
                request.decisionId(), request.actionDigest(), "ALLOW_ONCE", null, true);
        assertTrue(allowed.allowed());
        assertEquals("CONSUMED", service.findRequest(request.decisionId()).orElseThrow()
                .status().name());

        LegacyApprovalAdapter.DecisionResult repeated = adapter.decide(
                request.decisionId(), request.actionDigest(), "ALLOW_ONCE", null, true);
        assertFalse(repeated.allowed());
        assertFalse(repeated.rejected());
    }

    @Test
    void permanentAllowAndWrongDigestCannotPassCompatibilityBoundary() {
        ApprovalService service = service();
        LegacyApprovalAdapter adapter = new LegacyApprovalAdapter(service);
        ApprovalService.RequestCommand request = request("decision-legacy-approval-2", "sha256:legacy-2");
        adapter.persist(request);

        LegacyApprovalAdapter.DecisionResult permanent = adapter.decide(
                request.decisionId(), request.actionDigest(), "ALWAYS_TARGET", null, true);
        assertFalse(permanent.allowed());
        assertEquals("PERMANENT_APPROVAL_NOT_SUPPORTED", permanent.reasonCode());

        ApprovalService.RequestCommand second = request("decision-legacy-approval-3", "sha256:legacy-3");
        adapter.persist(second);
        LegacyApprovalAdapter.DecisionResult changed = adapter.decide(
                second.decisionId(), "sha256:changed", "ALLOW_ONCE", null, true);
        assertFalse(changed.allowed());
        assertEquals("APPROVAL_BINDING_MISMATCH", changed.reasonCode());
    }

    private ApprovalService service() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("legacy-approval.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-legacy-approval', 'Legacy Approval', 'ACTIVE',
                            'policy-legacy-approval', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-legacy-approval', 'org-legacy-approval', 'file', '.', 1, 0,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-legacy-approval', 'org-legacy-approval', 1,
                            '[\"filesystem.read\"]', '[\"space-legacy-approval\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-legacy-approval', 'org-legacy-approval', 'approval', 'test',
                            '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-legacy-approval', 'org-legacy-approval', 'role-legacy-approval',
                            'approval', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-legacy-approval', 'org-legacy-approval', 'space-legacy-approval',
                            'policy-legacy-approval', 1, 'test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-legacy-approval', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-legacy-approval', 'org-legacy-approval', 'mission-legacy-approval',
                            1, 'legacy-approval', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-legacy-approval', 'node-legacy-approval', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id, agent_profile_id,
                                                executor_id, status, created_at, updated_at)
                    VALUES ('agent-legacy-approval', 'run-legacy-approval', 'node-legacy-approval',
                            'profile-legacy-approval', NULL, 'RUNNING', 0, 0)
                    """);
            return null;
        });
        return new ApprovalService(database, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(2));
    }

    private ApprovalService.RequestCommand request(String decisionId, String digest) {
        return new ApprovalService.RequestCommand(new StableId(decisionId), ORG, RUN, AGENT,
                new StableId("action-" + decisionId), digest, "safe summary", RiskLevel.HIGH,
                DELEGATION, new PolicySetRef(POLICY, 1), "rule-approval", "filesystem.read",
                new ResourceSpaceRef(SPACE), Duration.ofMinutes(2));
    }
}
