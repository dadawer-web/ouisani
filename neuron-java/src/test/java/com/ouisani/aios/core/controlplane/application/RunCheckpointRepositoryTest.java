package com.ouisani.aios.core.controlplane.application;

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
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checkpoint facts are append-only, checksummed and conservative about replay. */
class RunCheckpointRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-08-26T03:30:00Z");
    private static final StableId ORG = new StableId("org-checkpoint-facts");
    private static final StableId RUN = new StableId("run-checkpoint-facts");
    private static final StableId NODE = new StableId("node-checkpoint-facts");
    private static final StableId SPACE = new StableId("space-checkpoint-facts");
    private static final StableId MISSION = new StableId("mission-checkpoint-facts");
    private static final StableId POLICY = new StableId("policy-checkpoint-facts");

    @TempDir
    Path tempDir;

    @Test
    void readOnlyCheckpointIsReusableButWriteCheckpointRequiresFreshAuthorization() {
        SqliteConnectionFactory database = database();
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        RunCheckpointRepository repository = new RunCheckpointRepository(database);

        RunCheckpoint read = RunCheckpoint.forNodeOutcome(
                new StableId("checkpoint-read-facts"), ORG, RUN, NODE, null,
                "sha256:read", "filesystem.read", "SUCCEEDED", "read result", NOW);
        assertTrue(journal.append(event("event-read-facts", 1, "read"), evidence("evidence-read-facts"),
                read).accepted());

        RunCheckpoint write = RunCheckpoint.forNodeOutcome(
                new StableId("checkpoint-write-facts"), ORG, RUN, NODE, null,
                "sha256:write", "filesystem.write", "SUCCEEDED", "write result", NOW.plusSeconds(1));
        assertTrue(journal.append(event("event-write-facts", 2, "write"),
                evidence("evidence-write-facts"), write).accepted());

        assertEquals(2, repository.findAll(ORG, RUN).size());
        assertEquals(List.of(read.checkpointId()), repository.reusableReadOnly(ORG, RUN).stream()
                .map(RunCheckpoint::checkpointId).toList());
        assertEquals(RunCheckpoint.Replayability.REAUTH_REQUIRED, write.replayability());
        assertFalse(write.mayReuseReadOnlyResult());

        assertTrue(repository.append(read, 1).accepted(),
                "same checkpoint and event sequence is idempotent");
        assertEquals(2, repository.findAll(ORG, RUN).size());
    }

    @Test
    void checksumTamperingFailsClosed() {
        SqliteConnectionFactory database = database();
        SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
        RunCheckpointRepository repository = new RunCheckpointRepository(database);
        RunCheckpoint checkpoint = RunCheckpoint.forNodeOutcome(
                new StableId("checkpoint-tamper-facts"), ORG, RUN, NODE, null,
                "sha256:tamper", "filesystem.read", "SUCCEEDED", "safe result", NOW);
        assertTrue(journal.append(event("event-tamper-facts", 1, "tamper"),
                evidence("evidence-tamper-facts"), checkpoint).accepted());

        SqliteTransaction.execute(database, connection -> {
            try (var statement = connection.prepareStatement(
                    "UPDATE run_checkpoints SET checksum = 'sha256:tampered' WHERE checkpoint_id = ?")) {
                statement.setString(1, checkpoint.checkpointId().value());
                statement.executeUpdate();
            }
            return null;
        });
        assertThrows(IllegalStateException.class, () -> repository.findLatest(ORG, RUN));
    }

    private EventEnvelope event(String eventId, long sequence, String operation) {
        return new EventEnvelope(SchemaVersion.V1_0, new StableId(eventId),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, NOW.plusSeconds(sequence),
                "trace-checkpoint", new EventPayload.Data("run.node.result",
                Map.of("state", "SUCCEEDED", "operation", operation)), ORG, null, null, null,
                SPACE, MISSION, RUN, NODE, POLICY);
    }

    private EvidenceRecord evidence(String id) {
        return new EvidenceRecord(new StableId(id), ORG, RUN, null, null, null, null, null,
                null, null, null, "CHECKPOINT_TEST", "checkpoint event", NOW,
                EvidenceStatus.EVIDENCE_GAP, "CHECKPOINT_SOURCE_UNLINKED");
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("run-checkpoint-facts.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate("""
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES ('org-checkpoint-facts', 'Checkpoint Facts', 'ACTIVE',
                            'policy-checkpoint-facts', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES ('space-checkpoint-facts', 'org-checkpoint-facts', 'file', '.', 0, 1,
                            '[]', NULL, 'test', 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES ('policy-checkpoint-facts', 'org-checkpoint-facts', 1,
                            '[\"filesystem.read\",\"filesystem.write\"]',
                            '[\"space-checkpoint-facts\"]', 'DENY', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES ('mission-checkpoint-facts', 'org-checkpoint-facts',
                            'space-checkpoint-facts', 'policy-checkpoint-facts', 1,
                            'checkpoint test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES ('mission-checkpoint-facts', 1, 'TEMPLATE', '[]', 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES ('run-checkpoint-facts', 'org-checkpoint-facts',
                            'mission-checkpoint-facts', 1, 'checkpoint-test', 'RUNNING', 0, 0)
                    """);
            connection.createStatement().executeUpdate("""
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES ('run-checkpoint-facts', 'node-checkpoint-facts', 'RUNNING', 0, 0)
                    """);
            return null;
        });
        return database;
    }
}
