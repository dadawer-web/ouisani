package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunIsolationLedgerTest {

    @TempDir
    Path tempDir;

    private SqliteConnectionFactory factory;
    private RunIsolationLedger ledger;
    private RunIsolationLedger.RunScope runA;
    private RunIsolationLedger.RunScope runB;

    @BeforeEach
    void setUp() throws Exception {
        factory = new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                tempDir.resolve("control-plane.sqlite3")));
        new SqliteMigrationRunner(factory).migrate();
        ledger = new RunIsolationLedger(factory);
        runA = scope("run-A", "resource-A");
        runB = scope("run-B", "resource-B");
        ledger.registerRun(runA);
        ledger.registerRun(runB);
    }

    @Test
    void concurrentRunsWithTheSameNodeNameKeepActionsApprovalsAndResourcesSeparate()
            throws Exception {
        AtomicInteger actionCalls = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var a = CompletableFuture.supplyAsync(() -> ledger.execute(
                    runA, "same-node-command", () -> {
                        actionCalls.incrementAndGet();
                        return new RunIsolationLedger.CommandResult("DONE",
                                runA.runId().value(), "same-node-command");
                    }), pool);
            var b = CompletableFuture.supplyAsync(() -> ledger.execute(
                    runB, "same-node-command", () -> {
                        actionCalls.incrementAndGet();
                        return new RunIsolationLedger.CommandResult("DONE",
                                runB.runId().value(), "same-node-command");
                    }), pool);

            assertEquals("run-A", a.get().runId());
            assertEquals("run-B", b.get().runId());
            assertEquals(2, actionCalls.get(), "same node name must not collapse two runs");
        } finally {
            pool.shutdownNow();
        }

        assertTrue(ledger.ownsResource(runA, runA.resourceRoot().resolve("out.txt")));
        assertFalse(ledger.ownsResource(runA, runB.resourceRoot().resolve("out.txt")));
        assertTrue(ledger.recordApproval(runA, "approval-1", "DENY"));
        assertTrue(ledger.recordApproval(runB, "approval-1", "ALLOW_ONCE"));
        assertEquals("DENY", ledger.approval(runA, "approval-1").decision());
        assertEquals("ALLOW_ONCE", ledger.approval(runB, "approval-1").decision());
    }

    @Test
    void interleavedEventsAreMonotonicAndCrossRunDuplicateEventIdsAreRejected() {
        assertTrue(ledger.append(runA, event(runA, 1, "event-A-1", ControlPlaneEvent.Type.RUN_STARTED)));
        assertTrue(ledger.append(runB, event(runB, 1, "event-B-1", ControlPlaneEvent.Type.RUN_STARTED)));
        assertTrue(ledger.append(runA, event(runA, 2, "event-A-2", ControlPlaneEvent.Type.RUN_PROGRESS)));
        assertTrue(ledger.append(runB, event(runB, 2, "event-B-2", ControlPlaneEvent.Type.RUN_PROGRESS)));
        assertFalse(ledger.append(runB, event(runB, 3, "event-A-2", ControlPlaneEvent.Type.RUN_PROGRESS)),
                "eventId is global, not run-local");
        assertFalse(ledger.append(runA, event(runA, 4, "event-A-4", ControlPlaneEvent.Type.RUN_PROGRESS)),
                "run sequence gaps are rejected");
    }

    @Test
    void cancellationAndEvidenceBelongToOneRunAndSummariesSurviveRestart() {
        assertTrue(ledger.append(runA, event(runA, 1, "event-A-start", ControlPlaneEvent.Type.RUN_STARTED)));
        assertTrue(ledger.append(runB, event(runB, 1, "event-B-start", ControlPlaneEvent.Type.RUN_STARTED)));
        ledger.cancel(runA, "user-cancelled");

        AtomicInteger cancelledCalls = new AtomicInteger();
        RunIsolationLedger.CommandResult denied = ledger.execute(runA, "after-cancel", () -> {
            cancelledCalls.incrementAndGet();
            return new RunIsolationLedger.CommandResult("BAD", runA.runId().value(), "after-cancel");
        });
        RunIsolationLedger.CommandResult other = ledger.execute(runB, "after-cancel", () ->
                new RunIsolationLedger.CommandResult("DONE", runB.runId().value(), "after-cancel"));
        assertEquals("DENIED_CANCELLED", denied.status());
        assertEquals("DONE", other.status());
        assertEquals(0, cancelledCalls.get());

        assertTrue(ledger.recordArtifact(runA, "artifact://run=run-A/output"));
        assertFalse(ledger.recordArtifact(runA, "artifact://run=run-B/output"));
        assertTrue(ledger.append(runA, event(runA, 2, "event-A-cancel", ControlPlaneEvent.Type.RUN_CANCELLED)));
        assertTrue(ledger.append(runB, event(runB, 2, "event-B-done", ControlPlaneEvent.Type.RUN_COMPLETED)));

        RunIsolationLedger restarted = new RunIsolationLedger(factory);
        restarted.registerRun(runA);
        restarted.registerRun(runB);
        var summaryA = restarted.summary(runA);
        var summaryB = restarted.summary(runB);
        assertEquals(java.util.List.of(1L, 2L), summaryA.sequences());
        assertEquals(java.util.List.of(1L, 2L), summaryB.sequences());
        assertTrue(summaryA.cancelled());
        assertFalse(summaryB.cancelled());
        assertTrue(restarted.isCancelled(runA));
        assertEquals("DENIED_CANCELLED", restarted.execute(runA, "after-restart", () ->
                new RunIsolationLedger.CommandResult("BAD", runA.runId().value(), "after-restart")).status());
        assertFalse(restarted.append(runB,
                event(runB, 3, "event-A-start", ControlPlaneEvent.Type.RUN_PROGRESS)),
                "global eventId uniqueness must survive restart");
        assertNotNull(summaryA.runId());
    }

    @Test
    void isolationLedgerDoesNotUseImplicitCurrentRunState() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/application/RunIsolationLedger.java"));
        String executable = source.replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("(?m)//.*$", "");
        assertFalse(executable.contains("ThreadLocal"));
        assertFalse(executable.contains("currentRun"));
        assertFalse(executable.contains("static final RunIsolationLedger"));
    }

    private RunIsolationLedger.RunScope scope(String runId, String resourceId) throws Exception {
        Path root = tempDir.resolve(resourceId);
        Files.createDirectories(root);
        return new RunIsolationLedger.RunScope(
                new StableId("org-p0-13"), new StableId("mission-p0-13"),
                new StableId(runId), new StableId(resourceId), root);
    }

    private static EventEnvelope event(RunIsolationLedger.RunScope scope, long sequence,
                                       String eventId, ControlPlaneEvent.Type type) {
        return new EventEnvelope(
                SchemaVersion.V1_0, new StableId(eventId), type, sequence,
                Instant.ofEpochMilli(1_000L + sequence), "trace-" + scope.runId().value(),
                new EventPayload.Data(type.name().toLowerCase(), Map.of("node", "same-node")),
                scope.organizationId(), null, null, null, scope.resourceSpaceId(),
                scope.missionId(), scope.runId(), null, null);
    }
}
