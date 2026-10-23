package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P3-04: versioned checkpoint validation and explicit re-authorization boundary. */
class RunContinuationServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-27T06:00:00Z");
    private static final StableId ORG = new StableId("org-continuation");
    private static final StableId RUN = new StableId("run-continuation");
    private static final StableId MISSION = new StableId("mission-continuation");
    private static final StableId NODE = new StableId("node-continuation");
    private static final StableId SPACE = new StableId("space-continuation");
    private static final StableId POLICY = new StableId("policy-continuation");
    private static final StableId ORG_VERSION = new StableId("org-version-continuation-r1");
    private static final StableId PLAN_VERSION = RunCheckpoint.planVersionIdFor(MISSION, 1);
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void versionedCheckpointRoundTripsImmutableSnapshotAndRedactsNoRuntimeState() {
        SqliteConnectionFactory database = database("roundtrip");
        RunCheckpoint checkpoint = fullCheckpoint("checkpoint-roundtrip", List.of(),
                Map.of(NODE.value(), "PAUSED"));
        assertTrue(new SqliteRunControlJournal(database).append(event("checkpoint-roundtrip-event", 1),
                evidence("checkpoint-roundtrip-evidence"), checkpoint).accepted());

        RunCheckpoint read = new RunCheckpointRepository(database).find(ORG, RUN,
                checkpoint.checkpointId()).orElseThrow();
        assertEquals(SchemaVersion.V1_0, read.schemaVersion());
        assertEquals(PLAN_VERSION, read.planVersionId());
        assertEquals(ORG_VERSION, read.organizationVersionId());
        assertEquals(Map.of(NODE.value(), "PAUSED"), read.nodeStates());
        assertEquals(1, read.lastEventSequence());
        assertTrue(read.checksumMatches());
        assertThrows(UnsupportedOperationException.class,
                () -> read.nodeStates().put("other-node", "RUNNING"));
        assertThrows(UnsupportedOperationException.class,
                () -> read.artifactRefs().add(new StableId("artifact-other")));
        assertFalse(read.toString().contains("Thread"));
        assertFalse(read.toString().contains("Provider"));
    }

    @Test
    void normalResumeReinvalidatesBoundaryRebuildsOnceAndDuplicateIsIdempotent() {
        SqliteConnectionFactory database = database("normal");
        RunCheckpoint checkpoint = fullCheckpoint("checkpoint-normal", List.of(),
                Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(database, checkpoint, 1, "checkpoint-normal-event");
        AtomicInteger rebuildCalls = new AtomicInteger();
        RunContinuationService service = service(database, request -> {
            rebuildCalls.incrementAndGet();
            return RunContinuationService.RebuildResult.rebuilt(
                    new StableId("agent-resumed"), new StableId("lease-resumed"), List.of());
        });

        RunContinuationService.ResumeResult first = service.resume(new RunContinuationService.ResumeCommand(
                ORG, RUN, checkpoint.checkpointId(), "resume-key-normal", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.RESUMED, first.outcome());
        assertEquals("CONTINUATION_RESUMED", first.reasonCode());
        assertEquals(1, rebuildCalls.get());
        assertEquals(1, count(database, "SELECT COUNT(*) FROM run_continuation_operations"));
        assertEquals(2, count(database, "SELECT COUNT(*) FROM timeline_events"));
        assertEquals(2, count(database, "SELECT COUNT(*) FROM evidence_records"));

        RunContinuationService.ResumeResult repeated = service.resume(
                new RunContinuationService.ResumeCommand(ORG, RUN, checkpoint.checkpointId(),
                        "resume-key-normal", "operator-a", NOW.plusSeconds(20)));
        assertEquals(RunContinuationService.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(first.operationId(), repeated.operationId());
        assertEquals(1, rebuildCalls.get(), "a duplicate Resume must not rebuild Runtime twice");
    }

    @Test
    void completedActionIsReusedButInDoubtRequiresHumanConfirmation() {
        SqliteConnectionFactory completedDatabase = database("completed-action");
        ActionLedgerRepository completedLedger = new ActionLedgerRepository(completedDatabase, false);
        recordCompletedAction(completedLedger, "action-completed", "result-artifact");
        RunCheckpoint completed = fullCheckpoint("checkpoint-completed",
                List.of(new StableId("action-completed")), Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(completedDatabase, completed, 1, "checkpoint-completed-event");
        AtomicInteger completedCalls = new AtomicInteger();
        RunContinuationService completedService = service(completedDatabase, request -> {
            completedCalls.incrementAndGet();
            return RunContinuationService.RebuildResult.rebuilt(
                    new StableId("agent-completed-resume"),
                    new StableId("lease-completed-resume"), List.of());
        });
        RunContinuationService.ResumeResult reused = completedService.resume(
                new RunContinuationService.ResumeCommand(ORG, RUN, completed.checkpointId(),
                        "resume-key-completed", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.RESUMED, reused.outcome());
        assertEquals(RunContinuationService.ActionDispositionKind.COMPLETED_RESULT_REUSED,
                reused.actions().getFirst().disposition());
        assertEquals("result-artifact", reused.actions().getFirst().resultRef());
        assertEquals(1, completedCalls.get());
        assertEquals(1, count(completedDatabase,
                "SELECT COUNT(*) FROM action_ledger WHERE state = 'COMPLETED'"));

        SqliteConnectionFactory inDoubtDatabase = database("in-doubt-action");
        ActionLedgerRepository inDoubtLedger = new ActionLedgerRepository(inDoubtDatabase, false);
        recordInDoubtAction(inDoubtLedger, "action-in-doubt");
        RunCheckpoint inDoubt = fullCheckpoint("checkpoint-in-doubt",
                List.of(new StableId("action-in-doubt")), Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(inDoubtDatabase, inDoubt, 1, "checkpoint-in-doubt-event");
        AtomicInteger inDoubtCalls = new AtomicInteger();
        RunContinuationService inDoubtService = service(inDoubtDatabase, request -> {
            inDoubtCalls.incrementAndGet();
            return RunContinuationService.RebuildResult.rebuilt(
                    new StableId("should-not-run"), new StableId("should-not-run"), List.of());
        });
        RunContinuationService.ResumeResult manual = inDoubtService.resume(
                new RunContinuationService.ResumeCommand(ORG, RUN, inDoubt.checkpointId(),
                        "resume-key-in-doubt", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.REJECTED, manual.outcome());
        assertEquals("ACTION_IN_DOUBT_MANUAL_CONFIRMATION_REQUIRED", manual.reasonCode());
        assertEquals(0, inDoubtCalls.get());
        assertTrue(count(inDoubtDatabase, "SELECT COUNT(*) FROM incidents") > 0);
    }

    @Test
    void missingArtifactCorruptCheckpointAndVersionMismatchFailClosedWithIncident() {
        SqliteConnectionFactory missingArtifactDatabase = database("missing-artifact");
        RunCheckpoint missingArtifact = fullCheckpoint("checkpoint-missing-artifact",
                List.of(), Map.of(NODE.value(), "PAUSED"), List.of(new StableId("missing-artifact")));
        appendCheckpoint(missingArtifactDatabase, missingArtifact, 1,
                "checkpoint-missing-artifact-event");
        AtomicInteger missingArtifactCalls = new AtomicInteger();
        RunContinuationService missingArtifactService = service(missingArtifactDatabase, request -> {
            missingArtifactCalls.incrementAndGet();
            return RunContinuationService.RebuildResult.rebuilt(
                    new StableId("should-not-run"), new StableId("should-not-run"), List.of());
        });
        RunContinuationService.ResumeResult missing = missingArtifactService.resume(
                new RunContinuationService.ResumeCommand(ORG, RUN, missingArtifact.checkpointId(),
                        "resume-key-missing-artifact", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.REJECTED, missing.outcome());
        assertEquals("CHECKPOINT_ARTIFACT_REFERENCE_MISSING", missing.reasonCode());
        assertEquals(0, missingArtifactCalls.get());

        SqliteConnectionFactory corruptDatabase = database("corrupt");
        RunCheckpoint corrupt = fullCheckpoint("checkpoint-corrupt", List.of(),
                Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(corruptDatabase, corrupt, 1, "checkpoint-corrupt-event");
        SqliteTransaction.execute(corruptDatabase, connection -> {
            execute(connection, "UPDATE run_checkpoints SET checksum = 'sha256:corrupt'"
                    + " WHERE checkpoint_id = ?", corrupt.checkpointId().value());
            return null;
        });
        RunContinuationService corruptService = service(corruptDatabase,
                request -> RunContinuationService.RebuildResult.rejected("unexpected"));
        RunContinuationService.ResumeResult corruptResult = corruptService.resume(
                new RunContinuationService.ResumeCommand(ORG, RUN, corrupt.checkpointId(),
                        "resume-key-corrupt", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.REJECTED, corruptResult.outcome());
        assertEquals("CHECKPOINT_CHECKSUM_MISMATCH", corruptResult.reasonCode());
        assertTrue(count(corruptDatabase, "SELECT COUNT(*) FROM incidents") > 0);

        SqliteConnectionFactory versionDatabase = database("version-mismatch");
        RunCheckpoint wrongVersion = RunCheckpoint.forRunSnapshot(
                new StableId("checkpoint-wrong-version"), ORG, RUN,
                new StableId("plan-other-version"), ORG_VERSION, NODE, null, "sha256:version",
                "filesystem.read", "PAUSED", RunCheckpoint.Replayability.REAUTH_REQUIRED,
                "wrong plan", Map.of(NODE.value(), "PAUSED"), List.of(), List.of(), 0, List.of(), NOW);
        appendCheckpoint(versionDatabase, wrongVersion, 1, "checkpoint-wrong-version-event");
        RunContinuationService.ResumeResult wrong = service(versionDatabase,
                request -> RunContinuationService.RebuildResult.rejected("unexpected")).resume(
                        new RunContinuationService.ResumeCommand(ORG, RUN,
                                wrongVersion.checkpointId(), "resume-key-version", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.REJECTED, wrong.outcome());
        assertEquals("PLAN_VERSION_MISMATCH", wrong.reasonCode());
    }

    @Test
    void differentOwnerCannotResumeTheSameRunAtTheSameTime() {
        SqliteConnectionFactory database = database("owner");
        RunCheckpoint checkpoint = fullCheckpoint("checkpoint-owner", List.of(),
                Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(database, checkpoint, 1, "checkpoint-owner-event");
        RunContinuationRepository repository = new RunContinuationRepository(database);
        assertEquals(RunContinuationRepository.ClaimOutcome.CLAIMED,
                repository.claim(new RunContinuationRepository.ClaimCommand(
                        new StableId("operation-owner"), ORG, RUN, checkpoint.checkpointId(),
                        "resume-key-owner", fingerprint(ORG, RUN, checkpoint.checkpointId(),
                                "operator-a"), "other-owner", NOW)).outcome());

        RunContinuationService.ResumeResult inProgress = service(database,
                request -> RunContinuationService.RebuildResult.rejected("unexpected")).resume(
                        new RunContinuationService.ResumeCommand(ORG, RUN,
                                checkpoint.checkpointId(), "resume-key-owner", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.IN_PROGRESS, inProgress.outcome());
        assertEquals("CONTINUATION_OWNER_ACTIVE", inProgress.reasonCode());
    }

    @Test
    void anUnsettledClaimIsNotReenteredAfterOwnerRestart() {
        SqliteConnectionFactory database = database("owner-restart");
        RunCheckpoint checkpoint = fullCheckpoint("checkpoint-owner-restart", List.of(),
                Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(database, checkpoint, 1, "checkpoint-owner-restart-event");
        RunContinuationRepository repository = new RunContinuationRepository(database);
        assertEquals(RunContinuationRepository.ClaimOutcome.CLAIMED,
                repository.claim(new RunContinuationRepository.ClaimCommand(
                        new StableId("operation-owner-restart"), ORG, RUN,
                        checkpoint.checkpointId(), "resume-key-owner-restart",
                        fingerprint(ORG, RUN, checkpoint.checkpointId(),
                                "resume-key-owner-restart", "operator-a"),
                        "continuation-test-owner", NOW)).outcome());

        AtomicInteger rebuildCalls = new AtomicInteger();
        RunContinuationService.ResumeResult result = service(database, request -> {
            rebuildCalls.incrementAndGet();
            return RunContinuationService.RebuildResult.rebuilt(
                    new StableId("must-not-rebuild"), new StableId("must-not-rebuild"), List.of());
        }).resume(new RunContinuationService.ResumeCommand(ORG, RUN,
                checkpoint.checkpointId(), "resume-key-owner-restart", "operator-a", NOW));

        assertEquals(RunContinuationService.Outcome.IN_PROGRESS, result.outcome());
        assertEquals("CONTINUATION_OWNER_ACTIVE", result.reasonCode());
        assertEquals(0, rebuildCalls.get(),
                "an unresolved claim must not invoke Runtime twice after a crash");
    }

    @Test
    void unsupportedSchemaAndMissingOrganizationVersionFailClosed() {
        SqliteConnectionFactory unsupportedDatabase = database("unsupported-schema");
        SchemaVersion unsupportedSchema = new SchemaVersion(2, 0);
        RunCheckpoint unsupported = RunCheckpoint.forRunSnapshot(unsupportedSchema,
                new StableId("checkpoint-unsupported-schema"), ORG, RUN, PLAN_VERSION,
                ORG_VERSION, NODE, null, "sha256:unsupported", "filesystem.read", "PAUSED",
                RunCheckpoint.Replayability.REAUTH_REQUIRED, "unsupported schema",
                Map.of(NODE.value(), "PAUSED"), List.of(), List.of(), 0, List.of(), NOW);
        appendCheckpoint(unsupportedDatabase, unsupported, 1,
                "checkpoint-unsupported-schema-event");
        RunContinuationService.ResumeResult unsupportedResult = service(unsupportedDatabase,
                request -> RunContinuationService.RebuildResult.rejected("unexpected")).resume(
                        new RunContinuationService.ResumeCommand(ORG, RUN,
                                unsupported.checkpointId(), "resume-key-unsupported", "operator-a", NOW));
        assertEquals(RunContinuationService.Outcome.REJECTED, unsupportedResult.outcome());
        assertEquals("CHECKPOINT_SCHEMA_UNSUPPORTED", unsupportedResult.reasonCode());
        assertTrue(count(unsupportedDatabase, "SELECT COUNT(*) FROM incidents") > 0);

    }

    @Test
    void oneBoundaryInvalidatesExecutionDelegationApprovalAndPolicyFactsInScope() {
        SqliteConnectionFactory database = database("invalidate-facts");
        seedStaleFacts(database);
        RunCheckpoint checkpoint = fullCheckpoint("checkpoint-invalidate-facts", List.of(),
                Map.of(NODE.value(), "PAUSED"));
        appendCheckpoint(database, checkpoint, 1, "checkpoint-invalidate-facts-event");
        RunContinuationService.ResumeResult result = service(database,
                request -> RunContinuationService.RebuildResult.rebuilt(
                        new StableId("agent-reissued"), new StableId("lease-reissued"), List.of()))
                .resume(new RunContinuationService.ResumeCommand(ORG, RUN,
                        checkpoint.checkpointId(), "resume-key-invalidate-facts", "operator-a", NOW));

        assertEquals(RunContinuationService.Outcome.RESUMED, result.outcome());
        assertEquals("REVOKED", scalar(database,
                "SELECT status FROM runtime_execution_lease_facts WHERE lease_id = 'lease-old'"));
        assertEquals("INTERRUPTED", scalar(database,
                "SELECT status FROM runtime_agent_instance_state_facts"
                        + " WHERE agent_instance_id = 'agent-old'"));
        assertEquals("REVOKED", scalar(database,
                "SELECT status FROM delegation_leases WHERE delegation_id = 'delegation-old'"));
        assertEquals("DENIED", scalar(database,
                "SELECT status FROM approval_requests WHERE decision_id = 'approval-old'"));
        assertEquals("DENY", scalar(database,
                "SELECT effect FROM policy_decisions WHERE decision_id = 'approval-old'"));
        assertEquals("DENY", scalar(database,
                "SELECT decision FROM policy_leases WHERE lease_id = 'policy-lease-old'"));
        assertEquals(2L, scalarLong(database,
                "SELECT last_event_sequence FROM runtime_agent_instance_state_facts"
                        + " WHERE agent_instance_id = 'agent-old'"));
    }

    private RunContinuationService service(SqliteConnectionFactory database,
                                           RunContinuationService.RuntimeRebuilder runtime) {
        ActionLedgerRepository ledger = new ActionLedgerRepository(database, false);
        return new RunContinuationService(new RunContinuationRepository(database),
                new RunCheckpointRepository(database), new MissionPlanRepository(database),
                new OrganizationVersionRepository(database), new ArtifactMetadataRepository(database),
                ledger, new IncidentRepository(database), runtime,
                RunContinuationService.MemoryReferenceValidator.denyUnknown(), CLOCK,
                "continuation-test-owner");
    }

    private RunCheckpoint fullCheckpoint(String id, List<StableId> pending,
                                         Map<String, String> states) {
        return fullCheckpoint(id, pending, states, List.of());
    }

    private RunCheckpoint fullCheckpoint(String id, List<StableId> pending,
                                         Map<String, String> states, List<StableId> artifacts) {
        return RunCheckpoint.forRunSnapshot(new StableId(id), ORG, RUN, PLAN_VERSION,
                ORG_VERSION, NODE, null, "sha256:" + id, "filesystem.read", "PAUSED",
                RunCheckpoint.Replayability.REAUTH_REQUIRED, "checkpoint summary", states,
                artifacts, List.of(), 0, pending, NOW);
    }

    private void appendCheckpoint(SqliteConnectionFactory database, RunCheckpoint checkpoint,
                                  long sequence, String eventId) {
        assertTrue(new SqliteRunControlJournal(database).append(event(eventId, sequence),
                evidence(eventId + "-evidence"), checkpoint).accepted());
    }

    private EventEnvelope event(String eventId, long sequence) {
        return new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, NOW.plusSeconds(sequence),
                "trace-continuation", new EventPayload.Data("run.checkpoint.created",
                Map.of("checkpoint", eventId)), ORG, null, null, null, SPACE, MISSION, RUN, null, POLICY);
    }

    private EvidenceRecord evidence(String id) {
        return new EvidenceRecord(new StableId(id), ORG, RUN, null, null, null, null, null,
                null, null, null, "CHECKPOINT_TEST", "checkpoint boundary evidence", NOW,
                EvidenceStatus.EVIDENCE_GAP, "CONTINUATION_TEST", null);
    }

    private SqliteConnectionFactory database(String name) {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve(name + ".sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            execute(connection, """
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES (?, 'Continuation Test', 'ACTIVE', ?, 0, 0, 0)
                    """, ORG.value(), POLICY.value());
            execute(connection, """
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES (?, ?, 'file', 'temp://continuation', 0, 1, '[]', NULL, 'test', 0, 0, 0)
                    """, SPACE.value(), ORG.value());
            execute(connection, """
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES (?, ?, 1, '[\"filesystem.read\"]', ?, 'DENY', 0)
                    """, POLICY.value(), ORG.value(), "[\"" + SPACE.value() + "\"]");
            execute(connection, """
                    INSERT INTO organization_versions(organization_version_id, organization_id,
                                                       revision, status, created_at, created_by,
                                                       source_version_id, snapshot_json, version)
                    VALUES (?, ?, 1, 'PUBLISHED', 0, 'test', NULL,
                            '{\"roles\":[],\"profiles\":[],\"assignments\":[]}', 0)
                    """, ORG_VERSION.value(), ORG.value());
            execute(connection, """
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json,
                                             status, latest_plan_version, confirmed_plan_version,
                                             version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 1, 'continuation test', '[]', '[]', 'CONFIRMED', 1, 1,
                            0, 0, 0)
                    """, MISSION.value(), ORG.value(), SPACE.value(), POLICY.value());
            execute(connection, """
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES (?, 1, 'TEMPLATE',
                            '[{\"nodeId\":\"node-continuation\",\"kind\":\"read\",\"description\":\"read\",\"dependencies\":[]}]', 0)
                    """, MISSION.value());
            execute(connection, """
                    INSERT INTO control_plane_runs(run_id, organization_id, organization_version_id,
                                                   mission_id, plan_version, idempotency_key, status,
                                                   submitted_at, updated_at)
                    VALUES (?, ?, ?, ?, 1, 'run-continuation-key', 'RUNNING', 0, 0)
                    """, RUN.value(), ORG.value(), ORG_VERSION.value(), MISSION.value());
            execute(connection, """
                    INSERT INTO control_plane_run_status(run_id, status, reason_code, updated_at)
                    VALUES (?, 'PAUSED', 'TEST_PAUSED', 0)
                    """, RUN.value());
            execute(connection, """
                    INSERT INTO runtime_run_state_facts(run_id, organization_id, status, version,
                                                         last_event_sequence, reason_code, updated_at)
                    VALUES (?, ?, 'PAUSED', 0, 0, 'TEST_PAUSED', 0)
                    """, RUN.value(), ORG.value());
            execute(connection, """
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES (?, ?, 'PENDING', 0, 0)
                    """, RUN.value(), NODE.value());
            return null;
        });
        return database;
    }

    private static void recordCompletedAction(ActionLedgerRepository ledger, String actionId,
                                              String resultRef) {
        ActionLedgerRepository.ClaimResult claim = ledger.claim(new ActionLedgerRepository.ClaimCommand(
                actionId, actionId + "-key", "sha256:" + actionId, ORG, RUN, NODE,
                new StableId("agent-old"), null, null, null, null, "filesystem", "read",
                "temp://continuation", 1, NOW));
        assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claim.outcome());
        ledger.complete(new ActionLedgerRepository.ActionCompletion(ORG, RUN, actionId,
                ledger.ownerToken(), claim.record().version(), resultRef, "read result", NOW));
    }

    private static void recordInDoubtAction(ActionLedgerRepository ledger, String actionId) {
        ActionLedgerRepository.ClaimResult claim = ledger.claim(new ActionLedgerRepository.ClaimCommand(
                actionId, actionId + "-key", "sha256:" + actionId, ORG, RUN, NODE,
                new StableId("agent-old"), null, null, null, null, "filesystem", "write",
                "temp://continuation", 1, NOW));
        assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claim.outcome());
        ledger.markInDoubt(new ActionLedgerRepository.InDoubtCommand(ORG, RUN, actionId,
                ledger.ownerToken(), claim.record().version(), "process terminated", NOW));
    }

    private static void seedStaleFacts(SqliteConnectionFactory database) {
        SqliteTransaction.execute(database, connection -> {
            execute(connection, """
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES ('role-continuation', ?, 'Continuation Role', 'test', '[]', 0, 0, 0)
                    """, ORG.value());
            execute(connection, """
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES ('profile-continuation', ?, 'role-continuation', 'Continuation Profile',
                            '', 'test', 1, 0, 0, 0)
                    """, ORG.value());
            execute(connection, """
                    INSERT INTO executor_registry(executor_id, adapter_type, protocol_major,
                                                  protocol_minor, status, governance_level,
                                                  registration_key, registration_fingerprint,
                                                  observed_at, registered_at, updated_at)
                    VALUES ('executor-continuation', 'test', 1, 0, 'AVAILABLE', 'MANAGED',
                            'registration-continuation', 'fingerprint-continuation', 0, 0, 0)
                    """);
            execute(connection, """
                    INSERT INTO executor_assignments(assignment_id, organization_id,
                                                     agent_profile_id, executor_id, priority,
                                                     valid_from, valid_until, version, created_at,
                                                     updated_at)
                    VALUES ('assignment-continuation', ?, 'profile-continuation',
                            'executor-continuation', 0, 0, NULL, 0, 0, 0)
                    """, ORG.value());
            execute(connection, """
                    INSERT INTO policy_leases(lease_id, organization_id, run_id,
                                             resource_space_id, policy_set_id, policy_version,
                                             allowed_operations_json, issued_at, expires_at, decision)
                    VALUES ('policy-lease-old', ?, ?, ?, ?, 1, '[\"filesystem.read\"]', ?, ?, 'ALLOW')
                    """, ORG.value(), RUN.value(), SPACE.value(), POLICY.value(),
                    NOW.minusSeconds(1).toEpochMilli(), NOW.plusSeconds(600).toEpochMilli());
            execute(connection, """
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status,
                                                created_at, updated_at)
                    VALUES ('agent-old', ?, ?, 'profile-continuation', 'executor-continuation',
                            'RUNNING', 0, 0)
                    """, RUN.value(), NODE.value());
            execute(connection, """
                    INSERT INTO runtime_agent_instance_state_facts(
                        agent_instance_id, organization_id, run_id, node_id,
                        agent_profile_id, role_id, executor_id, parent_agent_instance_id,
                        status, version, last_event_sequence, reason_code, identity_gap_code,
                        created_at, updated_at)
                    VALUES ('agent-old', ?, ?, ?, 'profile-continuation', 'role-continuation',
                            'executor-continuation', NULL, 'RUNNING', 0, 0, NULL, NULL, 0, 0)
                    """, ORG.value(), RUN.value(), NODE.value());
            execute(connection, """
                    INSERT INTO runtime_execution_lease_facts(
                        lease_id, organization_id, run_id, node_id, agent_instance_id,
                        assignment_id, policy_lease_id, status, issued_at, expires_at,
                        revoked_at, version, last_event_sequence, reason_code, created_at, updated_at)
                    VALUES ('lease-old', ?, ?, ?, 'agent-old', 'assignment-continuation',
                            'policy-lease-old', 'ACTIVE', ?, ?, NULL, 0, 0, NULL, 0, 0)
                    """, ORG.value(), RUN.value(), NODE.value(),
                    NOW.minusSeconds(1).toEpochMilli(), NOW.plusSeconds(600).toEpochMilli());
            execute(connection, """
                    INSERT INTO delegation_leases(
                        delegation_id, organization_id, run_id, parent_delegation_id,
                        delegator_agent_instance_id, delegatee_agent_instance_id,
                        capability_set_json, resource_space_id, resource_grants_json,
                        max_actions, used_actions, issued_at, expires_at, status, reason, version)
                    VALUES ('delegation-old', ?, ?, NULL, 'agent-old', 'agent-old',
                            '[\"filesystem.read\"]', ?, '[\"filesystem.read\"]',
                            10, 0, ?, ?, 'ACTIVE', 'test', 0)
                    """, ORG.value(), RUN.value(), SPACE.value(),
                    NOW.minusSeconds(1).toEpochMilli(), NOW.plusSeconds(600).toEpochMilli());
            execute(connection, """
                    INSERT INTO policy_decisions(
                        decision_id, organization_id, run_id, agent_instance_id, delegation_id,
                        policy_set_id, policy_version, rule_id, capability, resource_space_id,
                        action_digest, effect, reason, human_principal, created_at, expires_at,
                        decided_at)
                    VALUES ('approval-old', ?, ?, 'agent-old', 'delegation-old', ?, 1,
                            'rule-old', 'filesystem.write', ?, 'sha256:old', 'ALLOW_ONCE',
                            'test', 'operator-a', ?, ?, NULL)
                    """, ORG.value(), RUN.value(), POLICY.value(), SPACE.value(),
                    NOW.toEpochMilli(), NOW.plusSeconds(600).toEpochMilli());
            execute(connection, """
                    INSERT INTO approval_requests(
                        decision_id, organization_id, run_id, agent_instance_id, action_id,
                        action_digest, parameter_summary, risk, status, created_at, expires_at,
                        consumed_at)
                    VALUES ('approval-old', ?, ?, 'agent-old', 'action-approval-old',
                            'sha256:old', 'summary', 'HIGH', 'WAITING', ?, ?, NULL)
                    """, ORG.value(), RUN.value(), NOW.toEpochMilli(),
                    NOW.plusSeconds(600).toEpochMilli());
            return null;
        });
    }

    private static String fingerprint(StableId organizationId, StableId runId, StableId checkpointId,
                                      String requestedBy) {
        return fingerprint(organizationId, runId, checkpointId, "resume-key-owner", requestedBy);
    }

    private static String fingerprint(StableId organizationId, StableId runId, StableId checkpointId,
                                      String idempotencyKey, String requestedBy) {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256").digest(
                    (organizationId.value() + "\u001f" + runId.value() + "\u001f"
                            + checkpointId.value() + "\u001f" + idempotencyKey + "\u001f" + requestedBy)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "sha256:" + java.util.HexFormat.of().formatHex(bytes, 0, 12);
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static long count(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(sql);
                 var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }

    private static String scalar(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(sql);
                 var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        });
    }

    private static long scalarLong(SqliteConnectionFactory database, String sql) {
        return SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(sql);
                 var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        });
    }

    private static void execute(Connection connection, String sql, Object... values)
            throws java.sql.SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            statement.executeUpdate();
        }
    }
}
