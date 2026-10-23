package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.operation.CanonicalGovernanceContext;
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
import java.sql.ResultSet;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdapterOperationLedgerRepositoryTest {

    private static final Instant STARTED_AT = Instant.ofEpochMilli(2_000);

    @TempDir
    Path tempDir;

    @Test
    void startIsDurableAcrossRepositoryInstancesAndIdempotentByDigest() {
        SqliteConnectionFactory database = database("durable.sqlite3");
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        AdapterOperationLedgerRepository.StartCommand command = command(
                "org-ledger", "run-ledger", "executor-ledger", "start-ledger",
                "sha256:ledger-input");

        AdapterOperationLedgerRepository.StartWrite first = repository.start(command);
        assertTrue(first.created());
        assertEquals("UNLINKED", first.canonicalLinkStatus());

        // A new repository instance represents a restarted server.  It must
        // read the same Run/event facts rather than reconstructing them from
        // an in-memory operation map.
        AdapterOperationLedgerRepository restarted = new AdapterOperationLedgerRepository(database);
        AdapterOperationLedgerRepository.RunSnapshot snapshot = restarted.findRun(
                new StableId("org-ledger"), new StableId("run-ledger"),
                new StableId("executor-ledger"));
        assertEquals("SUCCEEDED", snapshot.status());
        assertEquals(3, snapshot.events().size());
        assertEquals(first.operationId(), snapshot.startOperationId());

        AdapterOperationLedgerRepository.StartWrite replay = restarted.start(command);
        assertFalse(replay.created());
        assertEquals(first.operationId(), replay.operationId());
        assertEquals(first.response(), replay.response());

        AdapterOperationLedgerRepository.StartCommand changed = command(
                "org-ledger", "run-ledger", "executor-ledger", "start-ledger",
                "sha256:different-input");
        AdapterOperationLedgerRepository.Rejected conflict = assertThrows(
                AdapterOperationLedgerRepository.Rejected.class,
                () -> restarted.start(changed));
        assertEquals(409, conflict.status());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());

        AdapterOperationLedgerRepository.Rejected scope = assertThrows(
                AdapterOperationLedgerRepository.Rejected.class,
                () -> restarted.findRun(new StableId("org-other"),
                        new StableId("run-ledger"), new StableId("executor-ledger")));
        assertEquals(403, scope.status());
        assertEquals("ORGANIZATION_SCOPE_DENIED", scope.code());
    }

    @Test
    void exchangeIsDurableAndDoesNotStoreSensitiveResponseText() {
        SqliteConnectionFactory database = database("exchange.sqlite3");
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "OK");
        response.put("secret", "do-not-store");
        response.put("nested", Map.of("authorization", "Bearer do-not-store"));

        AdapterOperationLedgerRepository.ExchangeWrite write = repository.recordExchange(
                new AdapterOperationLedgerRepository.ExchangeCommand(
                        "describe", "request-describe", "trace-describe", null, null,
                        null, "sha256:describe", response, STARTED_AT));
        assertTrue(write.created());
        assertEquals("NOT_APPLICABLE", write.canonicalLinkStatus());

        String stored = scalar(database,
                "SELECT response_json FROM adapter_operation_ledger WHERE operation_id = ?",
                write.operationId());
        assertNotNull(stored);
        assertFalse(stored.contains("do-not-store"));
        assertTrue(stored.contains("[REDACTED]"));

        AdapterOperationLedgerRepository restarted = new AdapterOperationLedgerRepository(database);
        assertEquals(1L, restarted.operationCounts().get("describe"));
    }

    @Test
    void linkedStartBridgesCanonicalTimelineAndEvidenceAndResultCanBeReversed() {
        SqliteConnectionFactory database = database("canonical.sqlite3");
        seedCanonicalRun(database);
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        AdapterOperationLedgerRepository.StartCommand command = command(
                "org-canonical", "run-canonical", "executor-canonical", "start-canonical",
                "sha256:canonical-input");

        AdapterOperationLedgerRepository.StartWrite start = repository.start(command);
        assertTrue(start.created());
        assertEquals("LINKED", start.canonicalLinkStatus());

        AdapterOperationLedgerRepository.RunSnapshot run = repository.findRun(
                new StableId("org-canonical"), new StableId("run-canonical"),
                new StableId("executor-canonical"));
        assertTrue(run.isCanonicalLinked());
        assertEquals("run-canonical", run.canonicalRunId());
        assertEquals("mission-canonical", run.canonicalMissionId());
        assertNotNull(run.canonicalEvidenceId());

        List<AdapterOperationLedgerRepository.EvidenceLink> startLinks =
                repository.findEvidenceByOperation(new StableId("org-canonical"),
                        new StableId("run-canonical"), start.operationId());
        assertEquals(1, startLinks.size());
        assertEquals("OPERATION", startLinks.getFirst().linkType());
        assertEquals(run.canonicalEvidenceId(), startLinks.getFirst().evidenceId().value());

        Map<String, Object> cancelResponse = Map.of(
                "status", "ALREADY_DONE",
                "runId", "run-canonical",
                "organizationId", "org-canonical",
                "executorId", "executor-canonical");
        AdapterOperationLedgerRepository.CancelWrite cancel = repository.cancel(
                new AdapterOperationLedgerRepository.CancelCommand(
                        new StableId("org-canonical"), new StableId("run-canonical"),
                        new StableId("executor-canonical"), "request-canonical-cancel",
                        "trace-canonical-cancel", "cancel-key-canonical", "sha256:cancel",
                        cancelResponse, Map.of("status", "SUCCEEDED"),
                        Instant.ofEpochMilli(4_000)));
        assertTrue(cancel.created());
        assertEquals("LINKED", cancel.canonicalLinkStatus());
        List<AdapterOperationLedgerRepository.EvidenceLink> cancelLinks =
                repository.findEvidenceByOperation(new StableId("org-canonical"),
                        new StableId("run-canonical"), cancel.operationId());
        assertEquals(1, cancelLinks.size());
        assertEquals("OPERATION", cancelLinks.getFirst().linkType());
        assertFalse(cancelLinks.getFirst().evidenceId().value().equals(run.canonicalEvidenceId()));

        Map<String, Object> result = Map.of(
                "status", "SUCCEEDED",
                "runId", "run-canonical",
                "summary", "result response");
        AdapterOperationLedgerRepository.ExchangeWrite resultWrite = repository.recordExchange(
                new AdapterOperationLedgerRepository.ExchangeCommand(
                        "result", "request-canonical-result", "trace-canonical-result",
                        new StableId("org-canonical"), new StableId("run-canonical"),
                        new StableId("executor-canonical"), "sha256:canonical-result", result,
                        Instant.ofEpochMilli(3_000)));
        assertEquals("LINKED", resultWrite.canonicalLinkStatus());

        List<AdapterOperationLedgerRepository.EvidenceLink> resultLinks =
                repository.findEvidenceByOperation(new StableId("org-canonical"),
                        new StableId("run-canonical"), resultWrite.operationId());
        assertEquals(1, resultLinks.size());
        assertEquals("RESULT", resultLinks.getFirst().linkType());
        assertEquals(run.canonicalEvidenceId(), resultLinks.getFirst().evidenceId().value());
        assertEquals(2, repository.findOperationsByEvidence(new StableId("org-canonical"),
                new StableId("run-canonical"), new StableId(run.canonicalEvidenceId())).size());

        long evidenceCount = scalarLong(database,
                "SELECT COUNT(*) FROM evidence_records WHERE organization_id = ? AND run_id = ?",
                "org-canonical", "run-canonical");
        long bridgeEventCount = scalarLong(database,
                "SELECT COUNT(*) FROM timeline_events WHERE organization_id = ? AND run_id = ? AND event_type = 'ERROR'",
                "org-canonical", "run-canonical");
        assertEquals(2L, evidenceCount);
        assertEquals(2L, bridgeEventCount);

        EvidenceRecord evidence = new EvidenceRepository(database)
                .find(new StableId("org-canonical"), new StableId(run.canonicalEvidenceId()))
                .orElseThrow();
        assertEquals("ADAPTER_OPERATION", evidence.kind());
        assertEquals(EvidenceStatus.EVIDENCE_GAP, evidence.status());
        assertEquals("ADAPTER_OPERATION_CONTEXT_GAP", evidence.gapCode());
        assertEquals("run-canonical", evidence.runId().value());
        assertEquals("executor-canonical", scalar(database,
                "SELECT executor_id FROM timeline_events WHERE event_id = ?",
                "adapter-bridge-event-" + digestForTest(start.operationId())));
        EvidenceRecord cancelEvidence = new EvidenceRepository(database)
                .find(new StableId("org-canonical"), cancelLinks.getFirst().evidenceId())
                .orElseThrow();
        assertEquals(EvidenceStatus.EVIDENCE_GAP, cancelEvidence.status());
        assertEquals("ADAPTER_OPERATION_CONTEXT_GAP", cancelEvidence.gapCode());
    }

    @Test
    void canonicalScopeMismatchRollsBackTheWholeAdapterWrite() {
        SqliteConnectionFactory database = database("scope.sqlite3");
        seedCanonicalRun(database);
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        AdapterOperationLedgerRepository.StartCommand wrongResource = command(
                "org-canonical", "run-canonical", "executor-canonical", "start-wrong-resource",
                "sha256:wrong-resource", "space-not-bound", "policy-org-canonical");

        AdapterOperationLedgerRepository.Rejected mismatch = assertThrows(
                AdapterOperationLedgerRepository.Rejected.class,
                () -> repository.start(wrongResource));
        assertEquals(422, mismatch.status());
        assertEquals("CANONICAL_CONTEXT_MISMATCH", mismatch.code());
        assertEquals(0L, scalarLong(database,
                "SELECT COUNT(*) FROM adapter_operation_run_facts", new Object[0]));
        assertEquals(0L, scalarLong(database,
                "SELECT COUNT(*) FROM adapter_operation_ledger", new Object[0]));
    }

    @Test
    void verifiedCanonicalGovernanceContextIsPersistedAndReversibleAfterRestart() {
        SqliteConnectionFactory database = database("governed.sqlite3");
        seedCanonicalRun(database);
        seedCanonicalGovernance(database);
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        CanonicalGovernanceContext governance = canonicalGovernance();

        AdapterOperationLedgerRepository.StartWrite start = repository.start(command(
                "org-canonical", "run-canonical", "executor-canonical", "start-governed",
                governance.actionDigest(), governance));
        assertTrue(start.created());
        assertEquals("LINKED", start.canonicalLinkStatus());

        AdapterOperationLedgerRepository.RunSnapshot run = repository.findRun(
                new StableId("org-canonical"), new StableId("run-canonical"),
                new StableId("executor-canonical"));
        assertEquals("VERIFIED", run.governanceContextStatus());
        assertEquals(governance, run.governanceContext());

        EvidenceRecord evidence = new EvidenceRepository(database)
                .find(new StableId("org-canonical"), new StableId(run.canonicalEvidenceId()))
                .orElseThrow();
        assertEquals(EvidenceStatus.VERIFIED, evidence.status());
        assertEquals(governance.actionId(), evidence.actionId());
        assertEquals(governance.delegationId(), evidence.delegationId());
        assertEquals(governance.policyDecisionId(), evidence.policyDecisionId());
        assertEquals(governance.approvalId(), evidence.approvalId());
        assertTrue(scalar(database,
                "SELECT payload_json FROM timeline_events WHERE event_id = ?",
                "adapter-bridge-event-" + digestForTest(start.operationId()))
                .contains("ADAPTER_OPERATION_CONTEXT_VERIFIED"));

        assertEquals(governance.actionId(), scalarId(database,
                "SELECT action_id FROM adapter_operation_ledger WHERE operation_id = ?",
                start.operationId()));
        assertEquals(governance.actionDigest(), scalar(database,
                "SELECT action_digest FROM adapter_operation_ledger WHERE operation_id = ?",
                start.operationId()));
        assertEquals("VERIFIED", scalar(database,
                "SELECT governance_context_status FROM adapter_operation_ledger WHERE operation_id = ?",
                start.operationId()));

        assertEquals(1, repository.findOperationsByAction(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.actionId()).size());
        assertEquals(1, repository.findOperationsByDelegation(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.delegationId()).size());
        assertEquals(1, repository.findOperationsByPolicyDecision(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.policyDecisionId()).size());
        assertEquals(1, repository.findOperationsByApproval(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.approvalId()).size());

        EvidenceRepository evidenceRepository = new EvidenceRepository(database);
        assertEquals(1, evidenceRepository.findByAction(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.actionId()).size());
        assertEquals(1, evidenceRepository.findByDelegation(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.delegationId()).size());
        assertEquals(1, evidenceRepository.findByPolicyDecision(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.policyDecisionId()).size());
        assertEquals(1, evidenceRepository.findByApproval(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.approvalId()).size());
        assertTrue(evidenceRepository.findByAction(new StableId("org-other"),
                new StableId("run-canonical"), governance.actionId()).isEmpty());

        AdapterOperationLedgerRepository.ExchangeWrite resultWrite = repository.recordExchange(
                new AdapterOperationLedgerRepository.ExchangeCommand(
                        "result", "request-governed-result", "trace-governed-result",
                        new StableId("org-canonical"), new StableId("run-canonical"),
                        new StableId("executor-canonical"), "sha256:governed-result",
                        Map.of("status", "SUCCEEDED", "runId", "run-canonical",
                                "organizationId", "org-canonical", "executorId", "executor-canonical"),
                        Instant.ofEpochMilli(6_000)));
        assertEquals("LINKED", resultWrite.canonicalLinkStatus());
        List<AdapterOperationLedgerRepository.EvidenceLink> resultLinks =
                repository.findEvidenceByOperation(new StableId("org-canonical"),
                        new StableId("run-canonical"), resultWrite.operationId());
        assertEquals(1, resultLinks.size());
        EvidenceRecord resultEvidence = evidenceRepository.find(new StableId("org-canonical"),
                        resultLinks.getFirst().evidenceId()).orElseThrow();
        assertEquals(EvidenceStatus.VERIFIED, resultEvidence.status());
        assertEquals(new StableId("result-canonical"), resultEvidence.resultId());
        assertEquals(governance.actionId(), resultEvidence.actionId());
        assertEquals(1, evidenceRepository.findByResult(new StableId("org-canonical"),
                new StableId("run-canonical"), new StableId("result-canonical")).size());
        assertEquals(2, repository.findOperationsByAction(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.actionId()).size());

        AdapterOperationLedgerRepository restarted = new AdapterOperationLedgerRepository(database);
        AdapterOperationLedgerRepository.RunSnapshot restored = restarted.findRun(
                new StableId("org-canonical"), new StableId("run-canonical"),
                new StableId("executor-canonical"));
        assertEquals(governance, restored.governanceContext());
        assertEquals(1, restarted.findOperationsByEvidence(new StableId("org-canonical"),
                new StableId("run-canonical"), new StableId(restored.canonicalEvidenceId())).size());
        assertEquals(2, restarted.findOperationsByAction(new StableId("org-canonical"),
                new StableId("run-canonical"), governance.actionId()).size());
        assertEquals(1, new EvidenceRepository(database).findByResult(
                new StableId("org-canonical"), new StableId("run-canonical"),
                new StableId("result-canonical")).size());
    }

    @Test
    void invalidCanonicalActionDigestIsRejectedBeforeAnyOperationFactIsCommitted() {
        SqliteConnectionFactory database = database("governed-digest.sqlite3");
        seedCanonicalRun(database);
        seedCanonicalGovernance(database);
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        CanonicalGovernanceContext invalid = new CanonicalGovernanceContext(
                new StableId("action-canonical"), "sha256:" + digestForTest("wrong"),
                new StableId("delegation-canonical"), new StableId("decision-canonical"),
                new StableId("decision-canonical"));

        AdapterOperationLedgerRepository.Rejected rejected = assertThrows(
                AdapterOperationLedgerRepository.Rejected.class,
                () -> repository.start(command("org-canonical", "run-canonical",
                        "executor-canonical", "start-invalid-governance",
                        invalid.actionDigest(), invalid)));
        assertEquals(409, rejected.status());
        assertEquals("CANONICAL_ACTION_DIGEST_MISMATCH", rejected.code());
        assertEquals(0L, scalarLong(database,
                "SELECT COUNT(*) FROM adapter_operation_ledger", new Object[0]));
        assertEquals(0L, scalarLong(database,
                "SELECT COUNT(*) FROM adapter_operation_run_facts", new Object[0]));
    }

    @Test
    void resultEvidenceRequiresTheCanonicalActionFactDigest() {
        SqliteConnectionFactory database = database("result-digest.sqlite3");
        seedCanonicalRun(database);
        seedCanonicalGovernance(database);
        AdapterOperationLedgerRepository repository = new AdapterOperationLedgerRepository(database);
        CanonicalGovernanceContext governance = canonicalGovernance();
        repository.start(command("org-canonical", "run-canonical", "executor-canonical",
                "start-result-digest", governance.actionDigest(), governance));

        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE execution_action_facts SET action_digest = ? WHERE action_id = ?")) {
                statement.setString(1, "sha256:" + digestForTest("tampered-action-fact"));
                statement.setString(2, governance.actionId().value());
                statement.executeUpdate();
            }
            return null;
        });

        AdapterOperationLedgerRepository.ExchangeWrite result = repository.recordExchange(
                new AdapterOperationLedgerRepository.ExchangeCommand(
                        "result", "request-result-digest", "trace-result-digest",
                        new StableId("org-canonical"), new StableId("run-canonical"),
                        new StableId("executor-canonical"), "sha256:result-digest",
                        Map.of("status", "SUCCEEDED", "runId", "run-canonical",
                                "organizationId", "org-canonical", "executorId", "executor-canonical"),
                        Instant.ofEpochMilli(6_000)));
        AdapterOperationLedgerRepository.EvidenceLink link = repository.findEvidenceByOperation(
                new StableId("org-canonical"), new StableId("run-canonical"), result.operationId())
                .getFirst();
        EvidenceRecord evidence = new EvidenceRepository(database)
                .find(new StableId("org-canonical"), link.evidenceId()).orElseThrow();
        assertEquals(EvidenceStatus.EVIDENCE_GAP, evidence.status());
        assertEquals("ADAPTER_RESULT_NOT_VERIFIED", evidence.gapCode());
        assertNull(evidence.resultId());
    }

    private SqliteConnectionFactory database(String fileName) {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve(fileName)));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        return database;
    }

    private static AdapterOperationLedgerRepository.StartCommand command(
            String organizationId, String runId, String executorId, String idempotencyKey,
            String digest) {
        return command(organizationId, runId, executorId, idempotencyKey, digest,
                "space-" + organizationId, "policy-" + organizationId);
    }

    private static AdapterOperationLedgerRepository.StartCommand command(
            String organizationId, String runId, String executorId, String idempotencyKey,
            String digest, String resourceSpaceId, String policySetId) {
        return command(organizationId, runId, executorId, idempotencyKey, digest,
                resourceSpaceId, policySetId, null);
    }

    private static AdapterOperationLedgerRepository.StartCommand command(
            String organizationId, String runId, String executorId, String idempotencyKey,
            String digest, CanonicalGovernanceContext governance) {
        return command(organizationId, runId, executorId, idempotencyKey, digest,
                "space-" + organizationId, "policy-" + organizationId, governance);
    }

    private static AdapterOperationLedgerRepository.StartCommand command(
            String organizationId, String runId, String executorId, String idempotencyKey,
            String digest, String resourceSpaceId, String policySetId,
            CanonicalGovernanceContext governance) {
        Map<String, Object> response = Map.of(
                "status", "ACCEPTED",
                "runId", runId,
                "organizationId", organizationId,
                "executorId", executorId);
        Map<String, Object> result = Map.of(
                "status", "SUCCEEDED",
                "runId", runId,
                "executorId", executorId);
        return new AdapterOperationLedgerRepository.StartCommand(
                new StableId(organizationId), new StableId(runId), new StableId(executorId),
                new StableId("node-" + runId), new StableId("profile-" + runId),
                new StableId("instance-" + runId), new StableId("assignment-" + runId),
                new StableId("lease-" + runId), new StableId(resourceSpaceId),
                new StableId(policySetId),
                "request-" + idempotencyKey, "trace-" + idempotencyKey, idempotencyKey, digest,
                false, response, result,
                List.of(
                        new AdapterOperationLedgerRepository.EventSpec(
                                "STARTED", "RUNNING", "adapter operation accepted"),
                        new AdapterOperationLedgerRepository.EventSpec(
                                "PROGRESS", "RUNNING", "adapter operation progressed"),
                        new AdapterOperationLedgerRepository.EventSpec(
                                "RESULT", "SUCCEEDED", "adapter operation completed")),
                STARTED_AT, governance);
    }

    private static CanonicalGovernanceContext canonicalGovernance() {
        return new CanonicalGovernanceContext(new StableId("action-canonical"),
                "sha256:" + digestForTest("canonical-governed-action"),
                new StableId("delegation-canonical"), new StableId("decision-canonical"),
                new StableId("decision-canonical"));
    }

    private static StableId scalarId(SqliteConnectionFactory database, String sql, Object... args) {
        return new StableId(scalar(database, sql, args));
    }

    private void seedCanonicalRun(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-canonical', 'Canonical Org', 'ACTIVE', 'policy-org-canonical', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_registry(executor_id, adapter_type, protocol_major,
                                                  protocol_minor, status, governance_level,
                                                  registration_key, registration_fingerprint,
                                                  observed_at, registered_at, updated_at)
                    VALUES ('executor-canonical', 'fixture', 1, 0, 'AVAILABLE', 'MANAGED',
                            'registration-canonical', 'fingerprint-canonical', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at,
                                                 updated_at)
                    VALUES ('role-canonical', 'org-canonical', 'Worker', 'canonical bridge worker',
                            '[]', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-run-canonical', 'org-canonical', 'role-canonical',
                            'Canonical Worker', '', 'run', 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO executor_assignments(assignment_id, organization_id,
                                                     agent_profile_id, executor_id, priority,
                                                     valid_from, valid_until, version, created_at,
                                                     updated_at)
                    VALUES ('assignment-run-canonical', 'org-canonical', 'profile-run-canonical',
                            'executor-canonical', 0, 0, 100000, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-org-canonical', 'org-canonical', 'file', '.', 1, 0,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-org-canonical', 'org-canonical', 1, '[\"read\"]',
                            '[\"space-org-canonical\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-canonical', 'org-canonical', 'space-org-canonical',
                            'policy-org-canonical', 1, 'canonical adapter bridge', '{}', '[]',
                            'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-canonical', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-canonical', 'org-canonical', 'mission-canonical', 1,
                            'canonical-start', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-canonical', 'node-run-canonical', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_leases(lease_id, organization_id, run_id, resource_space_id,
                                              policy_set_id, policy_version, allowed_operations_json,
                                              issued_at, expires_at, decision)
                    VALUES ('lease-run-canonical', 'org-canonical', 'run-canonical',
                            'space-org-canonical', 'policy-org-canonical', 1, '[\"read\"]',
                            0, 100000, 'ALLOW')
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status,
                                                created_at, updated_at)
                    VALUES ('instance-run-canonical', 'run-canonical', 'node-run-canonical',
                            'profile-run-canonical', 'executor-canonical', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO runtime_agent_instance_state_facts(
                        agent_instance_id, organization_id, run_id, node_id, agent_profile_id,
                        role_id, executor_id, parent_agent_instance_id, status, version,
                        last_event_sequence, reason_code, identity_gap_code, created_at, updated_at)
                    VALUES ('instance-run-canonical', 'org-canonical', 'run-canonical',
                            'node-run-canonical', 'profile-run-canonical', 'role-canonical',
                            'executor-canonical', NULL, 'RUNNING', 0, 0, NULL, NULL, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO runtime_execution_lease_facts(
                        lease_id, organization_id, run_id, node_id, agent_instance_id,
                        assignment_id, policy_lease_id, status, issued_at, expires_at,
                        revoked_at, version, last_event_sequence, reason_code, created_at,
                        updated_at)
                    VALUES ('lease-run-canonical', 'org-canonical', 'run-canonical',
                            'node-run-canonical', 'instance-run-canonical',
                            'assignment-run-canonical', 'lease-run-canonical', 'ACTIVE',
                            0, 100000, NULL, 0, 0, NULL, 0, 0)
                    """);
            return null;
        });
    }

    private void seedCanonicalGovernance(SqliteConnectionFactory database) {
        String actionDigest = "sha256:" + digestForTest("canonical-governed-action");
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status,
                                                created_at, updated_at)
                    VALUES ('instance-delegator-canonical', 'run-canonical', 'node-run-canonical',
                            'profile-run-canonical', 'executor-canonical', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO delegation_leases(
                        delegation_id, organization_id, run_id, parent_delegation_id,
                        delegator_agent_instance_id, delegatee_agent_instance_id,
                        capability_set_json, resource_space_id, resource_grants_json,
                        max_actions, used_actions, issued_at, expires_at, status, reason, version)
                    VALUES ('delegation-canonical', 'org-canonical', 'run-canonical', NULL,
                            'instance-delegator-canonical', 'instance-run-canonical',
                            '["read"]', 'space-org-canonical', '["read"]',
                            10, 0, 0, 100000, 'ACTIVE', 'canonical verification fixture', 0)
                    """);
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO policy_decisions(
                        decision_id, organization_id, run_id, agent_instance_id,
                        delegation_id, policy_set_id, policy_version, rule_id, capability,
                        resource_space_id, action_digest, effect, reason, human_principal,
                        created_at, expires_at, decided_at, identity_chain, resource_target,
                        requester, required_approver_role)
                    VALUES ('decision-canonical', 'org-canonical', 'run-canonical',
                            'instance-run-canonical', 'delegation-canonical',
                            'policy-org-canonical', 1, 'allow-canonical', 'read',
                            'space-org-canonical',
                            ?, 'ALLOW_ONCE',
                            'canonical verification fixture', 'operator-canonical',
                            0, 100000, 2000, 'canonical-identity-chain', 'canonical-target',
                            'requester-canonical', 'approver-canonical')
                    """)) {
                statement.setString(1, actionDigest);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO approval_requests(
                        decision_id, organization_id, run_id, agent_instance_id, action_id,
                        action_digest, parameter_summary, risk, status, created_at,
                        expires_at, consumed_at, identity_chain, capability, resource_target,
                        policy_set_id, policy_version, rule_id, requester, required_approver_role)
                    VALUES ('decision-canonical', 'org-canonical', 'run-canonical',
                            'instance-run-canonical', 'action-canonical',
                            ?,
                            'read canonical fixture', 'LOW', 'ALLOWED_ONCE', 0, 100000, NULL,
                            'canonical-identity-chain', 'read', 'canonical-target',
                            'policy-org-canonical', 1, 'allow-canonical',
                            'requester-canonical', 'approver-canonical')
                    """)) {
                statement.setString(1, actionDigest);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO action_ledger(
                        action_id, idempotency_key, action_digest, organization_id, run_id,
                        node_run_id, agent_instance_id, executor_id, delegation_id,
                        policy_decision_id, approval_id, tool, capability, target, state,
                        attempt, started_at, finished_at, result_ref, result_summary, error,
                        version, owner_token, created_at, updated_at)
                    VALUES ('action-canonical', 'action-key-canonical',
                            ?,
                            'org-canonical', 'run-canonical', 'node-run-canonical',
                            'instance-run-canonical', 'executor-canonical',
                            'delegation-canonical', 'decision-canonical', 'decision-canonical',
                            'fixture.read', 'read', 'canonical-target', 'EXECUTING',
                            1, 2000, NULL, NULL, NULL, NULL, 0, 'fixture-owner', 0, 2000)
                    """)) {
                statement.setString(1, actionDigest);
                statement.executeUpdate();
            }
            connection.createStatement().executeUpdate("""
                    INSERT INTO execution_route_facts(
                        route_decision_id, organization_id, run_id, node_id,
                        agent_profile_id, agent_instance_id, executor_id,
                        assignment_lease_id, policy_lease_id, policy_set_id,
                        policy_version, resource_space_id, rules_version, trace_id, created_at)
                    VALUES ('route-canonical', 'org-canonical', 'run-canonical',
                            'node-run-canonical', 'profile-run-canonical',
                            'instance-run-canonical', 'executor-canonical',
                            'lease-run-canonical', 'lease-run-canonical',
                            'policy-org-canonical', 1, 'space-org-canonical',
                            'rules-v1', 'trace-canonical', 2000)
                    """);
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO execution_action_facts(
                        action_id, organization_id, run_id, node_id, route_decision_id,
                        delegation_id, policy_decision_id, approval_id, agent_instance_id,
                        capability, operation, action_digest, parameter_summary, created_at)
                    VALUES ('action-canonical', 'org-canonical', 'run-canonical',
                            'node-run-canonical', 'route-canonical', 'delegation-canonical',
                            'decision-canonical', 'decision-canonical', 'instance-run-canonical',
                            'read', 'read', ?, 'canonical action', 2000)
                    """)) {
                statement.setString(1, actionDigest);
                statement.executeUpdate();
            }
            connection.createStatement().executeUpdate("""
                    INSERT INTO execution_result_facts(
                        result_id, organization_id, run_id, node_id, route_decision_id,
                        delegation_id, policy_decision_id, approval_id, action_id,
                        agent_instance_id, executor_id, result_status, summary, observed_at)
                    VALUES ('result-canonical', 'org-canonical', 'run-canonical',
                            'node-run-canonical', 'route-canonical', 'delegation-canonical',
                            'decision-canonical', 'decision-canonical', 'action-canonical',
                            'instance-run-canonical', 'executor-canonical', 'SUCCEEDED',
                            'canonical result', 5000)
                    """);
            return null;
        });
    }

    private static String scalar(SqliteConnectionFactory database, String sql, Object... args) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, args);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getString(1) : null;
                }
            }
        });
    }

    private static long scalarLong(SqliteConnectionFactory database, String sql, Object... args) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, args);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getLong(1) : 0L;
                }
            }
        });
    }

    private static void bind(PreparedStatement statement, Object[] args) throws Exception {
        for (int index = 0; index < args.length; index++) {
            Object value = args[index];
            if (value == null) statement.setObject(index + 1, null);
            else statement.setObject(index + 1, value);
        }
    }

    private static String digestForTest(String value) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte item : hash) result.append(String.format("%02x", item));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }
}
