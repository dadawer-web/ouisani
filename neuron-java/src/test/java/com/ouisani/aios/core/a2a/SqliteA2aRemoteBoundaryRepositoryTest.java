package com.ouisani.aios.core.a2a;

import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Durable trust-anchor and remote-event ledger tests using only a temp SQLite file. */
class SqliteA2aRemoteBoundaryRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-08-26T12:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void registrationIsIdempotentPersistentAndRevocable() {
        SqliteA2aRemoteBoundaryRepository repository = repository();
        A2aNodeDescriptor node = node("remote-node-repository", "env:A2A_REMOTE_NODE_KEY");

        SqliteA2aRemoteBoundaryRepository.RegistrationResult accepted =
                repository.register(node, NOW);
        SqliteA2aRemoteBoundaryRepository.RegistrationResult duplicate =
                repository.register(node, NOW.plusSeconds(1));
        SqliteA2aRemoteBoundaryRepository.RegistrationResult conflict = repository.register(
                node("remote-node-repository", "env:A2A_OTHER_KEY"), NOW.plusSeconds(2));

        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.ACCEPTED, accepted.status());
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.DUPLICATE, duplicate.status());
        assertEquals("A2A_NODE_TRUST_CONFLICT", conflict.reasonCode());

        SqliteA2aRemoteBoundaryRepository restarted = repository();
        assertEquals(1, restarted.activeNodes().size());
        assertEquals("env:A2A_REMOTE_NODE_KEY",
                restarted.activeNodes().get(0).getTrustAnchorRef());

        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.REVOKED,
                restarted.revoke(node.getNodeId(), NOW.plusSeconds(3)).status());
        assertTrue(repository().activeNodes().isEmpty());
    }

    @Test
    void eventLedgerSurvivesAnotherRepositoryInstanceAndRejectsCrossRunReuse() {
        SqliteA2aRemoteBoundaryRepository first = repository();
        SqliteA2aRemoteBoundaryRepository.EventClaim claim = first.beginEvent(
                "remote-event-repository", "remote-node-repository", "run-repository-a",
                "remote-event-repository", NOW);
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.ACCEPTED_FOR_PROCESSING,
                claim.status());

        SqliteA2aRemoteBoundaryRepository second = repository();
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.RETRY,
                second.beginEvent("remote-event-repository", "remote-node-repository",
                        "run-repository-a", "remote-event-repository", NOW.plusSeconds(1)).status());
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.COMPLETED,
                second.finishEvent("remote-event-repository", "remote-node-repository",
                        "run-repository-a", "remote-event-repository",
                        SqliteA2aRemoteBoundaryRepository.EventState.ACCEPTED,
                        "A2A_EVENT_ACCEPTED", NOW.plusSeconds(2)).status());

        SqliteA2aRemoteBoundaryRepository third = repository();
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.DUPLICATE,
                third.beginEvent("remote-event-repository", "remote-node-repository",
                        "run-repository-a", "remote-event-repository", NOW.plusSeconds(3)).status());
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.CONFLICT,
                third.beginEvent("remote-event-repository", "remote-node-repository",
                        "run-repository-b", "remote-event-repository", NOW.plusSeconds(4)).status());
        assertEquals(SqliteA2aRemoteBoundaryRepository.EventState.ACCEPTED,
                third.findEvent("remote-event-repository").orElseThrow().state());
    }

    @Test
    void rejectedPendingEventCannotBecomeAcceptedWithoutAnewEvent() {
        SqliteA2aRemoteBoundaryRepository repository = repository();
        repository.beginEvent("remote-event-rejected", "remote-node-repository",
                "run-repository", "remote-event-rejected", NOW);
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.COMPLETED,
                repository.finishEvent("remote-event-rejected", "remote-node-repository",
                        "run-repository", "remote-event-rejected",
                        SqliteA2aRemoteBoundaryRepository.EventState.REJECTED,
                        "A2A_POLICY_DENIED", NOW.plusSeconds(1)).status());
        SqliteA2aRemoteBoundaryRepository.EventClaim again = repository.beginEvent(
                "remote-event-rejected", "remote-node-repository", "run-repository",
                "remote-event-rejected", NOW.plusSeconds(2));
        assertEquals(SqliteA2aRemoteBoundaryRepository.Status.REJECTED, again.status());
        assertEquals("A2A_POLICY_DENIED", again.reasonCode());
        assertFalse(repository.findEvent("remote-event-rejected").isEmpty());
    }

    private SqliteA2aRemoteBoundaryRepository repository() {
        return new SqliteA2aRemoteBoundaryRepository(new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(tempDir.resolve("a2a-boundary.sqlite3"))));
    }

    private static A2aNodeDescriptor node(String id, String trustRef) {
        return new A2aNodeDescriptor(id, "http://127.0.0.1:19090", trustRef);
    }
}
