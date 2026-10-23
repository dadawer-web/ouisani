package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.AgentMessageCodec;
import com.ouisani.aios.core.controlplane.application.AgentMessageService;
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
import com.ouisani.aios.core.team.FileMailboxBackend;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the canonical file projection boundary across actual Java processes.
 * This is transport/ledger evidence only; it does not start an AgentAdapter.
 */
class FileMailboxCanonicalCrossProcessTest {

    private static final Instant NOW = Instant.parse("2026-08-27T00:00:00Z");
    private static final StableId ORG = new StableId("org-file-mailbox-process");
    private static final StableId RUN = new StableId("run-file-mailbox-process");
    private static final StableId SENDER = new StableId("agent-file-process-sender");
    private static final StableId RECEIVER = new StableId("agent-file-process-receiver");
    private static final StableId PLAN = new StableId("plan:mission-file-mailbox-process:v1");

    @TempDir
    Path tempDir;

    @Test
    void separateJavaProcessesShareCanonicalFileAndPersistentConsumedLedger() throws Exception {
        assertEquals(21, Runtime.version().feature(), "cross-process evidence must use Java 21");

        Path databasePath = tempDir.resolve("control-plane.sqlite3");
        Path mailboxRoot = tempDir.resolve("shared-mailbox");
        SqliteConnectionFactory database = database(databasePath);
        AgentMessageService messages = messages(database);
        AgentMessageEnvelope envelope = envelope();
        AgentMessageService.SendResult sent = messages.send(envelope, "cross-process-parent");
        assertEquals(AgentMessageService.Outcome.SENT, sent.outcome(), sent.reasonCode());

        FileMailboxBackend parentBackend = FileMailboxBackend.forRoot(mailboxRoot);
        parentBackend.enable("parent-jvm");
        CanonicalFileMailboxProjection projection = new CanonicalFileMailboxProjection(
                messages, parentBackend, Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals(CanonicalFileMailboxProjection.Status.PUBLISHED,
                projection.publish(envelope, sent).status());

        ChildResult first = runWorker("consume", databasePath, mailboxRoot);
        assertEquals(0, first.exitCode(), first.output());
        assertTrue(first.output().contains("consumed=1"), first.output());
        assertTrue(first.output().contains("callbacks=1"), first.output());

        // Recreate only the transport file, as a crashed/duplicated producer might do.
        assertEquals(FileMailboxBackend.Status.WRITTEN,
                parentBackend.writeCanonicalEnvelope(RECEIVER.value(), envelope.messageId().value(),
                        AgentMessageCodec.encode(envelope)).status());
        ChildResult second = runWorker("duplicate", databasePath, mailboxRoot);
        assertEquals(0, second.exitCode(), second.output());
        assertTrue(second.output().contains("duplicates=1"), second.output());
        assertTrue(second.output().contains("callbacks=0"), second.output());
    }

    private ChildResult runWorker(String mode, Path databasePath, Path mailboxRoot) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                        ? "java.exe" : "java");
        String classPath = processClassPath();
        Process process = new ProcessBuilder(
                java.toString(), "-cp", classPath, Worker.class.getName(), mode,
                databasePath.toString(), mailboxRoot.toString(), RECEIVER.value())
                .redirectErrorStream(true)
                .start();
        boolean finished = process.waitFor(30, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
            return new ChildResult(-1, "worker timeout");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new ChildResult(process.exitValue(), output);
    }

    private String processClassPath() {
        Set<String> entries = new LinkedHashSet<>();
        addCodeSource(entries, Worker.class);
        addCodeSource(entries, SqliteConnectionFactory.class);
        addCodeSource(entries, org.sqlite.JDBC.class);
        addCodeSource(entries, com.google.gson.Gson.class);
        addCodeSource(entries, org.slf4j.Logger.class);
        addCodeSource(entries, FileMailboxBackend.class);
        String surefirePath = System.getProperty("surefire.test.class.path", "");
        if (!surefirePath.isBlank()) {
            for (String entry : surefirePath.split(java.util.regex.Pattern.quote(
                    System.getProperty("path.separator")))) {
                if (!entry.isBlank()) entries.add(entry);
            }
        }
        return String.join(System.getProperty("path.separator"), entries);
    }

    private static void addCodeSource(Set<String> entries, Class<?> type) {
        if (type.getProtectionDomain().getCodeSource() != null
                && type.getProtectionDomain().getCodeSource().getLocation() != null) {
            try {
                entries.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                        .toAbsolutePath().normalize().toString());
            } catch (Exception ignored) {
                // A code source is only a test-runtime hint; omit an unreadable location.
            }
        }
    }

    /** Entry point executed in a separate JVM by the test above. */
    public static final class Worker {
        private Worker() { }

        public static void main(String[] args) {
            if (args.length != 4) throw new IllegalArgumentException("worker arguments invalid");
            Path databasePath = Path.of(args[1]);
            Path mailboxRoot = Path.of(args[2]);
            String receiverId = args[3];
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(databasePath));
            AgentMessageService messages = messages(database);
            FileMailboxBackend backend = FileMailboxBackend.forRoot(mailboxRoot);
            backend.enable("child-jvm");
            CanonicalFileMailboxProjection projection = new CanonicalFileMailboxProjection(
                    messages, backend, Clock.fixed(NOW, ZoneOffset.UTC));
            int[] callbacks = {0};
            CanonicalFileMailboxProjection.DrainResult result = projection.drain(
                    receiverId, ignored -> callbacks[0]++);
            System.out.printf(Locale.ROOT, "consumed=%d duplicates=%d rejected=%d callbacks=%d%n",
                    result.consumed(), result.duplicates(), result.rejected(), callbacks[0]);
        }
    }

    private static AgentMessageService messages(SqliteConnectionFactory database) {
        return new AgentMessageService(database,
                ignored -> new AgentMessageDelegationAuthorizer.Decision(
                        AgentMessageDelegationAuthorizer.Outcome.ALLOWED, "TEST_ALLOWED"),
                ignored -> new AgentMessageReferenceAuthorizer.Decision(
                        AgentMessageReferenceAuthorizer.Outcome.ALLOWED, "TEST_ALLOWED"),
                message -> new AgentMessagePublisher.PublishResult(
                        AgentMessagePublisher.Outcome.PUBLISHED, message.messageId(), "TEST_PUBLISHED"),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private AgentMessageEnvelope envelope() {
        return new AgentMessageEnvelope(SchemaVersion.V1_0, new StableId("message-file-mailbox-process"),
                ORG, RUN, PLAN, SENDER, null, RECEIVER, AgentMessageType.RESULT, null,
                new StableId("correlation-file-mailbox-process"), 1, NOW, ResultPayload.TYPE,
                new ResultPayload("SUCCEEDED", "safe cross process result", List.of(), List.of()),
                List.of(), List.of(), null);
    }

    private SqliteConnectionFactory database(Path databasePath) {
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(databasePath));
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
                VALUES ('org-file-mailbox-process', 'File Mailbox Process', 'ACTIVE',
                        'policy-file-mailbox-process', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                            root_locator, read_only, write_allowed,
                                            prohibited_ranges_json, secret_ref, retention_policy,
                                            version, created_at, updated_at)
                VALUES ('space-file-mailbox-process', 'org-file-mailbox-process', 'file', '.', 0, 1,
                        '[]', NULL, 'test', 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                        allowed_operations_json, resource_space_ids_json,
                                        default_decision, created_at)
                VALUES ('policy-file-mailbox-process', 'org-file-mailbox-process', 1, '["read"]',
                        '["space-file-mailbox-process"]', 'DENY', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                          policy_set_id, policy_version, goal,
                                          artifact_contract_json, acceptance_conditions_json, status,
                                          latest_plan_version, confirmed_plan_version, version,
                                          created_at, updated_at)
                VALUES ('mission-file-mailbox-process', 'org-file-mailbox-process',
                        'space-file-mailbox-process', 'policy-file-mailbox-process', 1,
                        'file mailbox process test', '{}', '[]', 'CONFIRMED', 1, 1, 0, 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                VALUES ('mission-file-mailbox-process', 1, 'TEMPLATE', '[]', 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                               idempotency_key, status, submitted_at, updated_at)
                VALUES ('run-file-mailbox-process', 'org-file-mailbox-process',
                        'mission-file-mailbox-process', 1, 'file-mailbox-process-start',
                        'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                VALUES ('run-file-mailbox-process', 'node-file-mailbox-process', 'RUNNING', 0, 0)
                """);
        connection.createStatement().executeUpdate("""
                INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                            agent_profile_id, executor_id, status, created_at, updated_at)
                VALUES ('agent-file-process-sender', 'run-file-mailbox-process',
                        'node-file-mailbox-process', NULL, NULL, 'RUNNING', 0, 0),
                       ('agent-file-process-receiver', 'run-file-mailbox-process',
                        'node-file-mailbox-process', NULL, NULL, 'RUNNING', 0, 0)
                """);
    }

    private record ChildResult(int exitCode, String output) { }
}
