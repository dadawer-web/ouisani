package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic persistence tests for the durable side-effect claim boundary. */
class ActionLedgerRepositoryTest {

    private static final StableId ORG = new StableId("org-p3-02");
    private static final StableId RUN = new StableId("run-p3-02");
    private static final StableId NODE = new StableId("node-p3-02");
    private static final StableId AGENT = new StableId("agent-instance-p3-02");
    private static final StableId EXECUTOR = new StableId("executor-p3-02");
    private static final StableId DELEGATION = new StableId("delegation-p3-02");
    private static final StableId POLICY = new StableId("policy-decision-p3-02");

    @Test
    void claimCompleteAndRestartReplayDoNotCallASecondOwner() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-ledger-");
        try {
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
            ActionLedgerRepository first = new ActionLedgerRepository(database);
            ActionLedgerRepository.ClaimResult claimed = first.claim(command("action-1", "digest-1", "key-1"));

            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, claimed.outcome());
            ActionRecord completed = first.complete(new ActionLedgerRepository.ActionCompletion(
                    ORG, RUN, "action-1", first.ownerToken(), claimed.record().version(),
                    "artifact://action-1", "ok", Instant.now()));
            assertEquals(ActionLedgerState.COMPLETED, completed.state());

            ActionLedgerRepository restarted = new ActionLedgerRepository(database);
            ActionLedgerRepository.ClaimResult replay = restarted.claim(command("action-1", "digest-1", "key-1"));
            assertEquals(ActionLedgerRepository.ClaimOutcome.REPLAY, replay.outcome());
            assertEquals("artifact://action-1", replay.record().resultRef());
            assertEquals("ok", replay.record().resultSummary());
            assertEquals(1, restarted.findAll(ORG, RUN).size());
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void sameKeyDifferentDigestAndDifferentContextAreConflicts() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-conflict-");
        try {
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
            ActionLedgerRepository repository = new ActionLedgerRepository(database);
            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED,
                    repository.claim(command("action-2", "digest-a", "same-key")).outcome());

            ActionLedgerRepository.ClaimResult digestConflict = repository.claim(
                    command("action-2", "digest-b", "same-key"));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CONFLICT, digestConflict.outcome());
            assertEquals("ACTION_DIGEST_CONFLICT", digestConflict.reasonCode());

            ActionLedgerRepository.ClaimResult identityConflict = repository.claim(
                    command("different-action", "digest-a", "same-key"));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CONFLICT, identityConflict.outcome());
            assertEquals("ACTION_CONTEXT_CONFLICT", identityConflict.reasonCode());

            ActionLedgerRepository.ClaimResult otherRun = repository.claim(
                    commandForRun("action-other-run", "digest-a", "same-key",
                            new StableId("run-p3-02-other")));
            assertEquals(ActionLedgerRepository.ClaimOutcome.CLAIMED, otherRun.outcome());
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void concurrentClaimsProduceOneOwner() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-concurrent-");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
            ActionLedgerRepository left = new ActionLedgerRepository(database, false);
            ActionLedgerRepository right = new ActionLedgerRepository(database, false);
            ActionLedgerRepository.ClaimCommand command = command("action-3", "digest-3", "key-3");
            CompletableFuture<ActionLedgerRepository.ClaimResult> first =
                    CompletableFuture.supplyAsync(() -> left.claim(command), pool);
            CompletableFuture<ActionLedgerRepository.ClaimResult> second =
                    CompletableFuture.supplyAsync(() -> right.claim(command), pool);
            List<ActionLedgerRepository.ClaimResult> results = List.of(first.join(), second.join());

            assertEquals(1, results.stream().filter(value ->
                    value.outcome() == ActionLedgerRepository.ClaimOutcome.CLAIMED).count());
            assertEquals(1, results.stream().filter(value ->
                    value.outcome() == ActionLedgerRepository.ClaimOutcome.IN_FLIGHT).count());
        } finally {
            pool.shutdownNow();
            deleteTree(directory);
        }
    }

    @Test
    void restartTurnsUnsettledClaimIntoInDoubtAndRejectsAutoRetry() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-restart-");
        try {
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
            ActionLedgerRepository beforeCrash = new ActionLedgerRepository(database);
            ActionLedgerRepository.ClaimResult claimed = beforeCrash.claim(
                    command("action-4", "digest-4", "key-4"));
            assertEquals(ActionLedgerState.EXECUTING, claimed.record().state());

            ActionLedgerRepository afterRestart = new ActionLedgerRepository(database);
            ActionRecord recovered = afterRestart.find(ORG, RUN, "key-4").orElseThrow();
            assertEquals(ActionLedgerState.IN_DOUBT, recovered.state());
            assertEquals("PROCESS_RESTART_IN_DOUBT", recovered.error());
            assertEquals(ActionLedgerRepository.ClaimOutcome.IN_DOUBT,
                    afterRestart.claim(command("action-4", "digest-4", "key-4")).outcome());
            assertThrows(ActionLedgerRepository.RepositoryException.class, () ->
                    beforeCrash.complete(new ActionLedgerRepository.ActionCompletion(
                            ORG, RUN, "action-4", beforeCrash.ownerToken(), claimed.record().version(),
                            "artifact://action-4", "must-not-complete", Instant.now())));
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void cancellationIsASettledStateAndCannotBeClaimedAgain() throws Exception {
        Path directory = Files.createTempDirectory("p3-02-cancel-");
        try {
            SqliteConnectionFactory database = new SqliteConnectionFactory(
                    SqliteDatabaseConfig.forPath(directory.resolve("control.db")));
            ActionLedgerRepository repository = new ActionLedgerRepository(database);
            ActionLedgerRepository.ClaimResult claim = repository.claim(
                    command("action-cancel", "digest-cancel", "key-cancel"));
            ActionRecord cancelled = repository.cancel(new ActionLedgerRepository.ActionCancellation(
                    ORG, RUN, "action-cancel", repository.ownerToken(), claim.record().version(),
                    "operator_requested", Instant.now()));
            assertEquals(ActionLedgerState.CANCELLED, cancelled.state());
            assertEquals(ActionLedgerRepository.ClaimOutcome.REPLAY,
                    repository.claim(command("action-cancel", "digest-cancel", "key-cancel")).outcome());
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void summariesAreRedactedAndBounded() {
        String value = "authorization=secret-value password:other-secret "
                + "AIOS-SUPER-SECRET-KEY and " + "x".repeat(700);
        String sanitized = ActionLedgerRepository.sanitize(value);
        assertFalse(sanitized.contains("secret-value"));
        assertFalse(sanitized.contains("other-secret"));
        assertFalse(sanitized.contains("AIOS-SUPER-SECRET-KEY"));
        assertTrue(sanitized.length() <= 513);
    }

    private static ActionLedgerRepository.ClaimCommand command(String actionId, String digest,
                                                                 String idempotencyKey) {
        return new ActionLedgerRepository.ClaimCommand(actionId, idempotencyKey, digest,
                ORG, RUN, NODE, AGENT, EXECUTOR, DELEGATION, POLICY, null,
                "file_write", "file_write", "/tmp/p3-02", 1, Instant.now());
    }

    private static void deleteTree(Path directory) throws Exception {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception failure) {
                    throw new RuntimeException(failure);
                }
            });
        }
    }

    private static ActionLedgerRepository.ClaimCommand commandForRun(String actionId, String digest,
                                                                       String idempotencyKey,
                                                                       StableId runId) {
        return new ActionLedgerRepository.ClaimCommand(actionId, idempotencyKey, digest,
                ORG, runId, NODE, AGENT, EXECUTOR, DELEGATION, POLICY, null,
                "file_write", "file_write", "/tmp/p3-02", 1, Instant.now());
    }
}
