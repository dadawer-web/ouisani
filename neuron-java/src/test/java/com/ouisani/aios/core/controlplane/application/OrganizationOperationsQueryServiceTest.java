package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrganizationOperationsQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant FROM = Instant.ofEpochMilli(0);
    private static final Instant TO = Instant.ofEpochMilli(2_000);

    @TempDir
    Path tempDir;

    @Test
    void aggregatesPersistedActionRiskApprovalRouteAndGovernanceFacts() {
        SqliteConnectionFactory database = database();
        seed(database);
        OrganizationOperationsQueryService service = new OrganizationOperationsQueryService(
                database, Clock.fixed(NOW, ZoneOffset.UTC));

        OrganizationOperationsQueryService.Snapshot snapshot = service.query(
                new OrganizationOperationsQueryService.Query("org-ops-a", null, FROM, TO));

        assertEquals("org-ops-a", snapshot.organizationId());
        assertEquals(4, snapshot.dimensions().size());
        assertEquals(1L, snapshot.dimensions().stream()
                .filter(value -> "ORGANIZATION".equals(value.dimension()))
                .findFirst().orElseThrow().recordedActionCount());
        assertEquals(1L, count(snapshot.actionRisk(), "HIGH"));
        assertEquals(1L, snapshot.approvals().waiting());
        assertEquals(0L, snapshot.approvals().denied());
        assertEquals(0L, snapshot.approvals().revoked());
        assertEquals(1L, snapshot.routes().failureCount());
        assertEquals(1L, snapshot.governance().claimedScopeCount());
        assertEquals(1L, snapshot.governance().governedScopeCount());
        assertEquals(100.0, snapshot.governance().governedCoveragePercent());
        assertFalse(snapshot.usage().known());
        assertEquals("UNKNOWN", snapshot.usage().status());
        assertFalse(snapshot.budget().known());
        assertTrue(snapshot.dataQuality().partial());
    }

    @Test
    void organizationAndRunFiltersDoNotLeakFactsAcrossScopes() {
        SqliteConnectionFactory database = database();
        seed(database);
        OrganizationOperationsQueryService service = new OrganizationOperationsQueryService(
                database, Clock.fixed(NOW, ZoneOffset.UTC));

        OrganizationOperationsQueryService.Snapshot other = service.query(
                new OrganizationOperationsQueryService.Query("org-ops-b", null, FROM, TO));
        assertEquals("org-ops-b", other.organizationId());
        assertTrue(other.dimensions().stream().allMatch(value -> "org-ops-b".equals(value.organizationId())));
        assertEquals(1L, count(other.actionRisk(), "LOW"));
        assertEquals(0L, count(other.actionRisk(), "HIGH"));
        assertEquals(1L, other.approvals().revoked());
        assertEquals(0L, other.routes().failureCount());

        OrganizationOperationsQueryService.Snapshot run = service.query(
                new OrganizationOperationsQueryService.Query(null, "run-ops-a", FROM, TO));
        assertEquals("run-ops-a", run.runId());
        assertTrue(run.dimensions().stream().allMatch(value -> "org-ops-a".equals(value.organizationId())));
        assertEquals(1L, count(run.actionRisk(), "HIGH"));
    }

    @Test
    void repeatedReadWithFixedClockIsTheSameServerSnapshotAndZeroIsNotUnknown() {
        SqliteConnectionFactory database = database();
        seed(database);
        OrganizationOperationsQueryService service = new OrganizationOperationsQueryService(
                database, Clock.fixed(NOW, ZoneOffset.UTC));
        OrganizationOperationsQueryService.Query query = new OrganizationOperationsQueryService.Query(
                "org-ops-a", null, FROM, TO);

        OrganizationOperationsQueryService.Snapshot first = service.query(query);
        OrganizationOperationsQueryService.Snapshot second = service.query(query);
        assertEquals(first, second);

        OrganizationOperationsQueryService.UsageSummary reportedZero =
                OrganizationOperationsQueryService.UsageSummary.reported(
                        0, 0, BigDecimal.ZERO, "USD");
        assertTrue(reportedZero.known());
        assertEquals(BigDecimal.ZERO, reportedZero.cost());
        assertFalse(first.usage().known());
        assertNotNull(first.usage().reason());
    }

    private long count(java.util.List<OrganizationOperationsQueryService.Count> counts,
                       String key) {
        return counts.stream().filter(value -> key.equals(value.key()))
                .mapToLong(OrganizationOperationsQueryService.Count::count).findFirst().orElse(0);
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("operations.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        return database;
    }

    private void seed(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id, version, created_at, updated_at)
                    VALUES ('org-ops-a', 'Operations A', 'ACTIVE', 'policy-ops-a', 0, 0, 0),
                           ('org-ops-b', 'Operations B', 'ACTIVE', 'policy-ops-b', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type, root_locator,
                                                read_only, write_allowed, prohibited_ranges_json, secret_ref,
                                                retention_policy, version, created_at, updated_at)
                    VALUES ('space-ops-a', 'org-ops-a', 'file', '.', 1, 0, '[]', NULL, 'test', 0, 0, 0),
                           ('space-ops-b', 'org-ops-b', 'file', '.', 1, 0, '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json, default_decision, created_at)
                    VALUES ('policy-ops-a', 'org-ops-a', 1, '[\"read\"]', '[\"space-ops-a\"]', 'DENY', 0),
                           ('policy-ops-b', 'org-ops-b', 1, '[\"read\"]', '[\"space-ops-b\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-ops-a', 'org-ops-a', 'Reader', 'read', '[]', 0, 0, 0),
                           ('role-ops-b', 'org-ops-b', 'Reader', 'read', '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id, display_name,
                                               instructions, memory_scope, active, version, created_at, updated_at)
                    VALUES ('profile-ops-a', 'org-ops-a', 'role-ops-a', 'Profile A', '', 'run', 1, 0, 0, 0),
                           ('profile-ops-b', 'org-ops-b', 'role-ops-b', 'Profile B', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id, policy_set_id,
                                              policy_version, goal, artifact_contract_json, acceptance_conditions_json,
                                              status, latest_plan_version, confirmed_plan_version, version, created_at, updated_at)
                    VALUES ('mission-ops-a', 'org-ops-a', 'space-ops-a', 'policy-ops-a', 1, 'read report', '[]', '[]',
                            'CONFIRMED', 1, 1, 0, 0, 0),
                           ('mission-ops-b', 'org-ops-b', 'space-ops-b', 'policy-ops-b', 1, 'read report', '[]', '[]',
                            'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-ops-a', 1, 'TEMPLATE', '[]', 0),
                           ('mission-ops-b', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, organization_version_id, mission_id,
                                                   plan_version, idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-ops-a', 'org-ops-a', NULL, 'mission-ops-a', 1, 'key-a', 'RUNNING', 0, 0),
                           ('run-ops-b', 'org-ops-b', NULL, 'mission-ops-b', 1, 'key-b', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-ops-a', 'node-ops-a', 'RUNNING', 0, 0),
                           ('run-ops-b', 'node-ops-b', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_registry(executor_id, adapter_type, protocol_major, protocol_minor,
                                                  status, governance_level, registration_key, registration_fingerprint,
                                                  observed_at, registered_at, updated_at)
                    VALUES ('executor-ops-a', 'fixture', 1, 0, 'AVAILABLE', 'GOVERNED', 'reg-a', 'fp-a', 1, 0, 0),
                           ('executor-ops-b', 'fixture', 1, 0, 'AVAILABLE', 'MANAGED', 'reg-b', 'fp-b', 1, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id, agent_profile_id,
                                                executor_id, status, created_at, updated_at)
                    VALUES ('agent-ops-a', 'run-ops-a', 'node-ops-a', 'profile-ops-a', 'executor-ops-a', 'RUNNING', 0, 0),
                           ('agent-ops-b', 'run-ops-b', 'node-ops-b', 'profile-ops-b', 'executor-ops-b', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_capabilities(executor_id, capability_id, capability_name,
                                                      schema_major, schema_minor, operations_json, minimum_governance)
                    VALUES ('executor-ops-a', 'cap-ops-a', 'read', 1, 0, '[\"read\"]', 'GOVERNED'),
                           ('executor-ops-b', 'cap-ops-b', 'read', 1, 0, '[\"read\"]', 'MANAGED')
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO delegation_leases(delegation_id, organization_id, run_id, parent_delegation_id,
                                                  delegator_agent_instance_id, delegatee_agent_instance_id,
                                                  capability_set_json, resource_space_id, resource_grants_json,
                                                  max_actions, used_actions, issued_at, expires_at, status, reason, version)
                    VALUES ('delegation-ops-a', 'org-ops-a', 'run-ops-a', NULL, 'agent-ops-a', 'agent-ops-a',
                            '[\"read\"]', 'space-ops-a', '[\"read\"]', 10, 0, 0, 2000, 'ACTIVE', 'fixture', 0),
                           ('delegation-ops-b', 'org-ops-b', 'run-ops-b', NULL, 'agent-ops-b', 'agent-ops-b',
                            '[\"read\"]', 'space-ops-b', '[\"read\"]', 10, 0, 0, 2000, 'ACTIVE', 'fixture', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_decisions(decision_id, organization_id, run_id, agent_instance_id,
                                                delegation_id, policy_set_id, policy_version, rule_id, capability,
                                                resource_space_id, action_digest, effect, reason, human_principal,
                                                created_at, expires_at, decided_at, identity_chain, resource_target,
                                                requester, required_approver_role)
                    VALUES ('decision-ops-a', 'org-ops-a', 'run-ops-a', 'agent-ops-a', 'delegation-ops-a',
                            'policy-ops-a', 1, 'rule-read', 'read', 'space-ops-a', 'sha256:ops-a', 'ALLOW_ONCE',
                            'fixture', 'fixture', 1, 2000, 1, 'org>agent', 'reports/read', 'requester', 'reviewer'),
                           ('decision-ops-b', 'org-ops-b', 'run-ops-b', 'agent-ops-b', 'delegation-ops-b',
                            'policy-ops-b', 1, 'rule-read', 'read', 'space-ops-b', 'sha256:ops-b', 'DENY',
                            'fixture', 'fixture', 1, 2000, 1, 'org>agent', 'reports/read', 'requester', 'reviewer')
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO approval_requests(decision_id, organization_id, run_id, agent_instance_id, action_id,
                                                 action_digest, parameter_summary, risk, status, created_at, expires_at,
                                                 consumed_at, identity_chain, capability, resource_target, policy_set_id,
                                                 policy_version, rule_id, requester, required_approver_role, revoked_at,
                                                 revoked_by, revocation_reason)
                    VALUES ('decision-ops-a', 'org-ops-a', 'run-ops-a', 'agent-ops-a', 'action-ops-a', 'sha256:ops-a',
                            'read', 'HIGH', 'WAITING', 1, 2000, NULL, 'org>agent', 'read', 'reports/read',
                            'policy-ops-a', 1, 'rule-read', 'requester', 'reviewer', NULL, NULL, NULL),
                           ('decision-ops-b', 'org-ops-b', 'run-ops-b', 'agent-ops-b', 'action-ops-b', 'sha256:ops-b',
                            'read', 'LOW', 'DENIED', 1, 2000, NULL, 'org>agent', 'read', 'reports/read',
                            'policy-ops-b', 1, 'rule-read', 'requester', 'reviewer', 1, 'operator', 'test revoke')
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO execution_route_facts(route_decision_id, organization_id, run_id, node_id,
                                                      agent_profile_id, agent_instance_id, executor_id,
                                                      assignment_lease_id, policy_lease_id, policy_set_id,
                                                      policy_version, resource_space_id, rules_version, trace_id, created_at)
                    VALUES ('route-ops-a', 'org-ops-a', 'run-ops-a', 'node-ops-a', 'profile-ops-a', 'agent-ops-a',
                            'executor-ops-a', 'lease-a', 'policy-lease-a', 'policy-ops-a', 1, 'space-ops-a',
                            'router.v2', 'trace-a', 1),
                           ('route-ops-b', 'org-ops-b', 'run-ops-b', 'node-ops-b', 'profile-ops-b', 'agent-ops-b',
                            'executor-ops-b', 'lease-b', 'policy-lease-b', 'policy-ops-b', 1, 'space-ops-b',
                            'router.v2', 'trace-b', 1)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO execution_action_facts(action_id, organization_id, run_id, node_id,
                                                       route_decision_id, delegation_id, policy_decision_id,
                                                       approval_id, agent_instance_id, capability, operation,
                                                       action_digest, parameter_summary, created_at)
                    VALUES ('action-ops-a', 'org-ops-a', 'run-ops-a', 'node-ops-a', 'route-ops-a',
                            'delegation-ops-a', 'decision-ops-a', 'decision-ops-a', 'agent-ops-a', 'read',
                            'read', 'sha256:ops-a', 'read', 1),
                           ('action-ops-b', 'org-ops-b', 'run-ops-b', 'node-ops-b', 'route-ops-b',
                            'delegation-ops-b', 'decision-ops-b', NULL, 'agent-ops-b', 'read',
                            'read', 'sha256:ops-b', 'read', 1)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO timeline_events(event_id, schema_version, event_type, sequence,
                                                event_timestamp, trace_id, organization_id, run_id,
                                                payload_json, created_at)
                    VALUES ('event-route-a', '1.0', 'ERROR', 1, 1, 'trace-a', 'org-ops-a', 'run-ops-a',
                            '{\"kind\":\"executor.route_rejected\",\"fields\":{\"reasonCode\":\"BLOCKED_NO_EXECUTOR\"}}', 1)
                    """);
            return null;
        });
    }
}
