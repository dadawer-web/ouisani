package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageService;
import com.ouisani.aios.core.controlplane.application.AgentMessageRepository;
import com.ouisani.aios.core.controlplane.application.CanonicalFileMailboxProjectionRepository;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageDelegationAuthorizer;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageEnvelope;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessagePublisher;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageReferenceAuthorizer;
import com.ouisani.aios.core.controlplane.domain.message.AgentMessageType;
import com.ouisani.aios.core.controlplane.domain.message.ResultPayload;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;
import com.ouisani.aios.core.team.AgentMailbox;
import com.ouisani.aios.core.team.FileMailboxBackend;
import com.ouisani.aios.core.team.MailMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Canonical-only admission and durable idempotency tests for FileMailbox. */
class FileMailboxCanonicalBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-08-27T00:00:00Z");
    private static final StableId ORG = new StableId("org-file-mailbox");
    private static final StableId RUN = new StableId("run-file-mailbox");
    private static final StableId SENDER = new StableId("agent-file-sender");
    private static final StableId RECEIVER = new StableId("agent-file-receiver");
    private static final StableId MISSION = new StableId("mission-file-mailbox");
    private static final StableId PLAN = new StableId("plan:mission-file-mailbox:v1");

    @TempDir
    Path tempDir;

    @Test
    void legacyMailMessageWriteReadAndWatcherAreDeniedWithoutMutation() {
        FileMailboxBackend backend = FileMailboxBackend.forRoot(tempDir.resolve("mailbox"));
        backend.enable("node-legacy-boundary");
        MailMessage message = new MailMessage("sender", "receiver",
                MailMessage.MessageType.STATUS_UPDATE, "legacy payload");

        assertThrows(IllegalStateException.class, () -> backend.deliverToFs("receiver", message));
        assertThrows(IllegalStateException.class, () -> backend.readFromFs("receiver"));
        assertThrows(IllegalStateException.class,
                () -> backend.startWatching("receiver", new AgentMailbox("receiver")));
        assertEquals(0, backend.getInboxSize("receiver"));
        assertFalse(Files.exists(tempDir.resolve("mailbox").resolve("receiver").resolve("inbox")));
    }

    @Test
    void legacyBulkClearIsDeniedAndCannotDeleteUnclaimedMessages() throws Exception {
        FileMailboxBackend backend = FileMailboxBackend.forRoot(tempDir.resolve("clear-mailbox"));
        backend.enable("node-clear-boundary");
        Path legacyInbox = backend.getInboxPath("receiver");
        Files.createDirectories(legacyInbox);
        Path legacyMessage = legacyInbox.resolve("legacy-001.msg");
        Files.writeString(legacyMessage, "legacy message must remain inspectable");

        IllegalStateException refusal = assertThrows(IllegalStateException.class,
                () -> backend.clearInbox("receiver"));

        assertEquals("FILE_MAILBOX_CANONICAL_CLEAR_REQUIRED", refusal.getMessage());
        assertTrue(Files.exists(legacyMessage), "bulk cleanup must not delete an unclaimed message");
        assertEquals(1, backend.getInboxSize("receiver"));
    }

    @Test
    void canonicalProjectionIsDurableAndTwoBackendInstancesDoNotDuplicate() {
        SqliteConnectionFactory database = database();
        AgentMessageService messages = messages(database);
        AgentMessageEnvelope envelope = result("message-file-mailbox", 1);
        AgentMessageService.SendResult sent = messages.send(envelope, "file-mailbox-test");
        assertEquals(AgentMessageService.Outcome.SENT, sent.outcome(), sent.reasonCode());

        FileMailboxBackend firstBackend = FileMailboxBackend.forRoot(tempDir.resolve("shared-mailbox"));
        FileMailboxBackend secondBackend = FileMailboxBackend.forRoot(tempDir.resolve("shared-mailbox"));
        firstBackend.enable("process-a");
        secondBackend.enable("process-b");
        CanonicalFileMailboxProjection first = new CanonicalFileMailboxProjection(
                messages, firstBackend, Clock.fixed(NOW, ZoneOffset.UTC));
        CanonicalFileMailboxProjection second = new CanonicalFileMailboxProjection(
                messages, secondBackend, Clock.fixed(NOW, ZoneOffset.UTC));

        assertEquals(CanonicalFileMailboxProjection.Status.PUBLISHED,
                first.publish(envelope, sent).status());
        assertEquals(CanonicalFileMailboxProjection.Status.DUPLICATE,
                second.publish(envelope, messages.send(envelope)).status());

        List<AgentMessageEnvelope> delivered = new ArrayList<>();
        CanonicalFileMailboxProjection.DrainResult drain = second.drain(
                RECEIVER.value(), delivered::add);
        assertEquals(1, drain.consumed());
        assertEquals(envelope, delivered.getFirst());
        assertEquals(CanonicalFileMailboxProjectionRepository.State.CONSUMED,
                second.ledger().find(envelope.messageId()).orElseThrow().state());

        // Recreate the same transport file after a simulated process restart.
        assertEquals(FileMailboxBackend.Status.WRITTEN,
                secondBackend.writeCanonicalEnvelope(RECEIVER.value(), envelope.messageId().value(),
                        com.ouisani.aios.core.controlplane.application.AgentMessageCodec.encode(envelope))
                        .status());
        List<AgentMessageEnvelope> replay = new ArrayList<>();
        CanonicalFileMailboxProjection.DrainResult duplicateDrain = first.drain(
                RECEIVER.value(), replay::add);
        assertEquals(0, duplicateDrain.consumed());
        assertEquals(1, duplicateDrain.duplicates());
        assertTrue(replay.isEmpty());
    }

    @Test
    void crossScopeProjectionAndConsumerFailureAreFailClosed() {
        SqliteConnectionFactory database = database();
        AgentMessageService messages = messages(database);
        AgentMessageEnvelope envelope = result("message-file-mailbox-failure", 1);
        AgentMessageService.SendResult sent = messages.send(envelope);
        FileMailboxBackend backend = FileMailboxBackend.forRoot(tempDir.resolve("failure-mailbox"));
        backend.enable("process-failure");
        CanonicalFileMailboxProjection projection = new CanonicalFileMailboxProjection(
                messages, backend, Clock.fixed(NOW, ZoneOffset.UTC));

        assertEquals(CanonicalFileMailboxProjectionRepository.Status.REJECTED,
                projection.ledger().claimPublication(envelope.messageId(),
                        new StableId("org-other"), RUN, RECEIVER.value(), NOW).status());
        assertEquals(CanonicalFileMailboxProjection.Status.PUBLISHED,
                projection.publish(envelope, sent).status());

        CanonicalFileMailboxProjection.DrainResult failed = projection.drain(
                RECEIVER.value(), ignored -> { throw new IllegalStateException("consumer failure"); });
        assertEquals(1, failed.rejected());
        assertEquals(CanonicalFileMailboxProjectionRepository.State.FAILED,
                projection.ledger().find(envelope.messageId()).orElseThrow().state());

        List<AgentMessageEnvelope> retry = new ArrayList<>();
        CanonicalFileMailboxProjection.DrainResult noReplay = projection.drain(
                RECEIVER.value(), retry::add);
        assertEquals(1, noReplay.rejected());
        assertTrue(retry.isEmpty(), "failed callbacks must not be automatically replayed");
    }

    private AgentMessageService messages(SqliteConnectionFactory database) {
        return new AgentMessageService(database,
                ignored -> new AgentMessageDelegationAuthorizer.Decision(
                        AgentMessageDelegationAuthorizer.Outcome.ALLOWED, "TEST_ALLOWED"),
                ignored -> new AgentMessageReferenceAuthorizer.Decision(
                        AgentMessageReferenceAuthorizer.Outcome.ALLOWED, "TEST_ALLOWED"),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(), "TEST_PUBLISHED"),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private AgentMessageEnvelope result(String messageId, long sequence) {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId(messageId), ORG, RUN,
                PLAN, SENDER, null, RECEIVER, AgentMessageType.RESULT, null,
                new StableId("correlation-" + messageId), sequence, NOW, ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "safe result", List.of(), List.of()),
                List.of(), List.of(), null);
    }

    private SqliteConnectionFactory database() {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("control-plane.sqlite3")));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        SqliteTransaction.execute(database, connection -> {
            insertFixture(connection);
            return null;
        });
        return database;
    }

    private static void insertFixture(Connection connection) throws Exception {
        connection.createStatement().executeUpdate("""
                INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                          version, created_at, updated_at)
                VALUES ('org-file-mailbox', 'File Mailbox', 'ACTIVE', 'policy-file-mailbox', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-file-mailbox', 'org-file-mailbox', 'file', '.', 0, 1,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-file-mailbox', 'org-file-mailbox', 1, '["read"]',
                        '["space-file-mailbox"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-file-mailbox', 'org-file-mailbox', 'space-file-mailbox',
                        'policy-file-mailbox', 1, 'file mailbox test', '{}', '[]', 'CONFIRMED',
                        1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-file-mailbox', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-file-mailbox', 'org-file-mailbox', 'mission-file-mailbox', 1,
                        'file-mailbox-start', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-file-mailbox', 'node-file-mailbox', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-file-sender', 'run-file-mailbox', 'node-file-mailbox',
                        NULL, NULL, 'RUNNING', 0, 0),
                       ('agent-file-receiver', 'run-file-mailbox', 'node-file-mailbox',
                        NULL, NULL, 'RUNNING', 0, 0)
                """);
    }
}
