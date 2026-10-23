package com.ouisani.aios.core.controlplane.application;

import java.io.IOException;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLeaseStatus;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.health.HeartbeatWindow;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentType;
import com.ouisani.aios.core.controlplane.domain.runtime.NodeRunLifecycleState;
import com.ouisani.aios.core.controlplane.domain.runtime.RunLifecycleState;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.llm.LlmRateLimitException;
import com.ouisani.aios.core.llm.ProviderCallContext;
import com.ouisani.aios.core.llm.ProviderCircuitBreaker;
import com.ouisani.aios.core.llm.ProviderCircuitKey;
import com.ouisani.aios.core.llm.ProviderFailureCategory;
import com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import com.ouisani.aios.core.persistence.sqlite.SqliteMigrationRunner;
import com.ouisani.aios.core.persistence.sqlite.SqliteProviderCircuitStateStore;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Deterministic Stage 3 fault-injection harness.  This class is test-only:
 * it composes the already implemented durable boundaries and never calls a
 * real Provider, Executor, Tool, network endpoint, or user data directory.
 */
final class P309FaultInjectionScenarioRunner {

    private static final Instant BASE_TIME = Instant.parse("2026-08-28T04:00:00Z");
    private static final String CLOCK_DOMAIN = "p309-clock";

    private P309FaultInjectionScenarioRunner() {
    }

    static Report runShort(Path root, int iterations) {
        Objects.requireNonNull(root, "fault-injection root must not be null");
        if (iterations < 1) throw new IllegalArgumentException("iterations must be positive");
        try {
            Files.createDirectories(root);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("cannot create fault-injection root", failure);
        }

        Path databasePath = root.resolve("p3-09-fault-injection.sqlite3");
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(databasePath));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        MutableClock clock = new MutableClock(BASE_TIME);
        Metrics metrics = new Metrics();

        for (int iteration = 0; iteration < iterations; iteration++) {
            for (FaultScenario scenario : FaultScenario.values()) {
                Instant scenarioTime = BASE_TIME.plusSeconds(iteration * 1_000L
                        + scenario.ordinal() * 10L);
                clock.set(scenarioTime);
                Fixture fixture = new Fixture(iteration, scenario);
                seedRun(database, fixture, scenarioTime);
                RuntimeStateRepository runtime = new RuntimeStateRepository(database);
                SqliteRunControlJournal journal = new SqliteRunControlJournal(database);
                startRun(runtime, journal, fixture, scenarioTime);
                new EvidenceRepository(database).insert(new EvidenceRecord(
                        id(fixture, "boundary-evidence"), fixture.organization(), fixture.run(),
                        null, null, null, null, null, null, null, null,
                        "P309_FAULT_BOUNDARY", "deterministic fault boundary recorded",
                        scenarioTime, EvidenceStatus.EVIDENCE_GAP, "FAULT_INJECTION_BOUNDARY"));

                boolean safeBoundary = runScenario(database, runtime, journal, fixture,
                        clock, scenarioTime, metrics, iteration == 0);
                if (safeBoundary) metrics.safeBoundarySuccesses++;
                metrics.covered.add(fixture.scenario());
                metrics.scenarioCounts.merge(fixture.scenario(), 1, Integer::sum);
                verifyDurableFacts(database, runtime, journal, fixture, metrics);
            }
        }
        return metrics.report(iterations);
    }

    /**
     * The explicit soak entry point is intentionally separate from the short
     * test.  It is invoked only by the p3-09-soak Maven profile and therefore
     * cannot make ordinary mvn test wait for 24 hours.
     */
    static Report runForDuration(Path root, Duration duration) {
        Objects.requireNonNull(duration, "soak duration must not be null");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("soak duration must be positive");
        }
        long durationNanos;
        try {
            durationNanos = duration.toNanos();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("soak duration is too large", overflow);
        }
        long deadline = System.nanoTime() + durationNanos;
        Report aggregate = null;
        int batch = 0;
        do {
            Report current = runShort(root.resolve("batch-" + batch++), 1);
            aggregate = aggregate == null ? current : aggregate.plus(current);
        } while (System.nanoTime() < deadline);
        return aggregate;
    }

    private static boolean runScenario(SqliteConnectionFactory database,
                                       RuntimeStateRepository runtime,
                                       SqliteRunControlJournal journal,
                                       Fixture fixture,
                                       MutableClock clock,
                                       Instant now,
                                       Metrics metrics,
                                       boolean firstIteration) {
        return switch (fixture.scenario()) {
            case BACKEND_RESTART -> backendRestart(runtime, journal, fixture, metrics);
            case PROCESS_KILL -> processKill(database, runtime, journal, fixture, now,
                    metrics, firstIteration);
            case EXECUTOR_LOSS -> executorLoss(database, runtime, journal, fixture, clock,
                    now, metrics);
            case RATE_LIMITED_429 -> rateLimited429(database, runtime, journal, fixture,
                    clock, now, metrics);
            case EXECUTOR_TIMEOUT -> executorTimeout(database, runtime, journal, fixture,
                    now);
            case DUPLICATE_CALLBACK -> duplicateCallback(database, runtime, journal, fixture,
                    now, metrics);
            case OUT_OF_ORDER_EVENT -> outOfOrderEvent(runtime, journal, fixture, now);
            case NETWORK_BLIP -> networkBlip(runtime, journal, fixture, now);
            case SQLITE_BUSY -> sqliteBusy(database, runtime, journal, fixture, now);
            case ARTIFACT_TEMPORARILY_UNAVAILABLE -> artifactUnavailable(database, runtime,
                    journal, fixture, clock, now);
            case APPROVAL_EXPIRED -> approvalExpired(database, runtime, journal, fixture,
                    clock, now, metrics);
            case MANUAL_PAUSE -> manualPause(runtime, journal, fixture, now);
        };
    }

    private static boolean backendRestart(RuntimeStateRepository runtime,
                                          SqliteRunControlJournal journal,
                                          Fixture fixture,
                                          Metrics metrics) {
        journal.recoverAfterStartup();
        require(runtime.findRun(fixture.organization(), fixture.run()).orElseThrow().state()
                        == RunLifecycleState.INTERRUPTED,
                "backend restart did not persist INTERRUPTED boundary");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.INTERRUPTED,
                "PROCESS_RESTART_NODE_BOUNDARY", metricsNow(journal, fixture));
        return true;
    }

    private static boolean processKill(SqliteConnectionFactory database,
                                       RuntimeStateRepository runtime,
                                       SqliteRunControlJournal journal,
                                       Fixture fixture,
                                       Instant now,
                                       Metrics metrics,
                                       boolean actualProcessKill) {
        ActionContext action = actionContext(fixture, now, "process-kill");
        if (actualProcessKill) {
            runKilledChild(database, action);
        } else {
            ActionLedgerRepository ledger = new ActionLedgerRepository(database);
            ActionLedgerRepository.ClaimResult claimed = ledger.claim(action.command());
            require(claimed.outcome() == ActionLedgerRepository.ClaimOutcome.CLAIMED,
                    "process-kill boundary was not claimed");
        }
        ActionLedgerRepository restarted = new ActionLedgerRepository(database);
        var record = restarted.findByActionId(fixture.organization(), fixture.run(),
                action.actionId().value()).orElseThrow();
        require(record.state().name().equals("IN_DOUBT"),
                "process kill must make old owner claim IN_DOUBT");
        require(restarted.claim(action.command()).outcome()
                        == ActionLedgerRepository.ClaimOutcome.IN_DOUBT,
                "IN_DOUBT action was eligible for an automatic retry");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.INTERRUPTED,
                "PROCESS_KILL_ACTION_IN_DOUBT", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.INTERRUPTED,
                "PROCESS_KILL_ACTION_IN_DOUBT", metricsNow(journal, fixture));
        return true;
    }

    private static boolean executorLoss(SqliteConnectionFactory database,
                                        RuntimeStateRepository runtime,
                                        SqliteRunControlJournal journal,
                                        Fixture fixture,
                                        MutableClock clock,
                                        Instant now,
                                        Metrics metrics) {
        DomainEventPublisher publisher = P309FaultInjectionScenarioRunner::published;
        ExecutorRegistry registry = new ExecutorRegistry(database, publisher, clock);
        StableId oldExecutor = id(fixture, "executor-old");
        StableId replacementExecutor = id(fixture, "executor-replacement");
        registerExecutor(registry, fixture, oldExecutor, "old");
        registerExecutor(registry, fixture, replacementExecutor, "replacement");
        ExecutorHealthService health = new ExecutorHealthService(registry,
                new ExecutorHealthRepository(database), new IncidentRepository(database),
                new RuntimeAgentLeaseRepository(database), publisher, clock,
                new HeartbeatWindow(Duration.ofSeconds(30), Duration.ofSeconds(90)),
                () -> 1L, CLOCK_DOMAIN);
        require(health.heartbeat(new ExecutorHealthService.HeartbeatRequest(oldExecutor, 1L,
                        now, CLOCK_DOMAIN, ExecutorStatus.AVAILABLE, "p309-ready")).accepted(),
                "executor heartbeat was not accepted");
        health.evaluateMissing(1L + healthWindowNanos(), now.plusSeconds(90), CLOCK_DOMAIN);
        require(registry.find(oldExecutor).orElseThrow().registration().status()
                        == ExecutorStatus.OFFLINE, "executor loss did not become OFFLINE");
        require(!registry.isAssignable(oldExecutor), "OFFLINE executor remained assignable");
        require(!new IncidentRepository(database).findAllGlobal().isEmpty(),
                "executor loss did not create a durable Incident");

        if (!writeReplacementEvidence(database, fixture, replacementExecutor, clock, now)) {
            metrics.replacementEvidenceIncomplete++;
        }
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.BLOCKED,
                "EXECUTOR_OFFLINE_WAITING_MANUAL_REPLACEMENT", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.PAUSED,
                "EXECUTOR_OFFLINE_WAITING_MANUAL_REPLACEMENT", metricsNow(journal, fixture));
        return true;
    }

    private static boolean rateLimited429(SqliteConnectionFactory database,
                                           RuntimeStateRepository runtime,
                                           SqliteRunControlJournal journal,
                                           Fixture fixture,
                                           MutableClock clock,
                                           Instant now,
                                           Metrics metrics) {
        ProviderCircuitKey key = new ProviderCircuitKey("fake-provider",
                "p309-account-" + fixture.iteration(), "model-a");
        ProviderCircuitBreaker breaker = new ProviderCircuitBreaker(clock,
                new SqliteProviderCircuitStateStore(database), Duration.ofSeconds(10), 1,
                0d, () -> 0d);
        ProviderCircuitIncidentCoordinator coordinator = new ProviderCircuitIncidentCoordinator(
                new IncidentRepository(database), runtime, journal,
                P309FaultInjectionScenarioRunner::published, clock);
        breaker.setListener(coordinator);
        FakeProvider provider = new FakeProvider(breaker, key, fixture, now, metrics);
        provider.callOnceAndReturn429();
        provider.callWhileOpen();
        require(provider.sentCalls == 1, "OPEN provider circuit sent a second request");
        require(provider.selfHealingCalls == 0,
                "429 unexpectedly entered a self-healing loop");

        ProviderCircuitBreaker restarted = new ProviderCircuitBreaker(clock,
                new SqliteProviderCircuitStateStore(database), Duration.ofSeconds(10), 1,
                0d, () -> 0d);
        boolean blockedAfterRestart = false;
        try {
            restarted.acquire(key).close();
        } catch (LlmRateLimitException expected) {
            blockedAfterRestart = true;
        }
        require(blockedAfterRestart, "provider circuit did not survive composition restart");
        require(runtime.findNode(fixture.organization(), fixture.run(), fixture.node())
                        .orElseThrow().state() == NodeRunLifecycleState.WAITING_PROVIDER,
                "429 did not mark node WAITING_PROVIDER");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.BLOCKED,
                "PROVIDER_CIRCUIT_WAITING_MANUAL_DECISION", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.BLOCKED,
                "PROVIDER_CIRCUIT_WAITING_MANUAL_DECISION", metricsNow(journal, fixture));
        return true;
    }

    private static boolean executorTimeout(SqliteConnectionFactory database,
                                            RuntimeStateRepository runtime,
                                            SqliteRunControlJournal journal,
                                            Fixture fixture,
                                            Instant now) {
        FakeExecutor executor = new FakeExecutor(FakeExecutor.Mode.TIMEOUT);
        require(executor.invoke() == FakeExecutor.Result.TIMEOUT,
                "timeout fixture did not produce TIMEOUT");
        IncidentRepository incidents = new IncidentRepository(database);
        IncidentRepository.MutationResult incident = incidents.openOrUpdate(
                new IncidentRepository.OpenCommand(id(fixture, "incident-timeout"),
                        "run/" + fixture.run().value() + "/node/" + fixture.node().value()
                                + "/executor-timeout", IncidentType.NODE_WAITING_RECOVERY,
                        IncidentSeverity.HIGH,
                        new com.ouisani.aios.core.controlplane.domain.incident.IncidentImpact(
                                fixture.organization(), fixture.run(), null, fixture.node(),
                                "executor-timeout"), List.of(),
                        "wait for a bounded timeout decision; do not rerun an unknown action", now));
        require(incident.accepted(), "timeout Incident was not persisted");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.INTERRUPTED,
                "EXECUTOR_TIMEOUT", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.INTERRUPTED,
                "EXECUTOR_TIMEOUT", metricsNow(journal, fixture));
        return true;
    }

    private static boolean duplicateCallback(SqliteConnectionFactory database,
                                              RuntimeStateRepository runtime,
                                              SqliteRunControlJournal journal,
                                              Fixture fixture,
                                              Instant now,
                                              Metrics metrics) {
        ActionContext action = actionContext(fixture, now, "duplicate-callback");
        ActionLedgerRepository ledger = new ActionLedgerRepository(database);
        ActionLedgerRepository.ClaimResult first = ledger.claim(action.command());
        require(first.outcome() == ActionLedgerRepository.ClaimOutcome.CLAIMED,
                "duplicate callback initial claim failed");
        FakeTool tool = new FakeTool();
        tool.execute(first);
        ledger.complete(new ActionLedgerRepository.ActionCompletion(fixture.organization(),
                fixture.run(), action.actionId().value(), ledger.ownerToken(),
                first.record().version(), "result-ref-" + action.actionId().value(),
                "deterministic fake result", now));
        ActionLedgerRepository.ClaimResult duplicate = ledger.claim(action.command());
        tool.execute(duplicate);
        require(duplicate.outcome() == ActionLedgerRepository.ClaimOutcome.REPLAY,
                "duplicate callback did not replay completed result");
        metrics.duplicateSideEffects += tool.duplicateExecutions;
        require(tool.executions == 1 && tool.duplicateExecutions == 0,
                "duplicate callback reached FakeTool twice");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.SUCCEEDED,
                "DUPLICATE_CALLBACK_REPLAY", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.SUCCEEDED,
                "DUPLICATE_CALLBACK_REPLAY", metricsNow(journal, fixture));
        return true;
    }

    private static boolean outOfOrderEvent(RuntimeStateRepository runtime,
                                            SqliteRunControlJournal journal,
                                            Fixture fixture,
                                            Instant now) {
        long futureSequence = journal.nextSequence(fixture.organization(), fixture.run()) + 1;
        RuntimeStateRepository.TransitionResult rejected = runtime.transitionRun(
                new RuntimeStateRepository.RunTransition(fixture.organization(), fixture.run(),
                        runtime.findRun(fixture.organization(), fixture.run()).orElseThrow().version(),
                        RunLifecycleState.BLOCKED, "OUT_OF_ORDER_EVENT",
                        event(fixture, futureSequence, null, now, "run.progress",
                                Map.of("phase", "BLOCKED"))));
        require(rejected.outcome() == RuntimeStateRepository.Outcome.CONFLICT
                        && "RUN_EVENT_SEQUENCE_CONFLICT".equals(rejected.reasonCode()),
                "out-of-order event was accepted");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.SUCCEEDED,
                "OUT_OF_ORDER_EVENT_REJECTED", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.SUCCEEDED,
                "OUT_OF_ORDER_EVENT_REJECTED", metricsNow(journal, fixture));
        return true;
    }

    private static boolean networkBlip(RuntimeStateRepository runtime,
                                        SqliteRunControlJournal journal,
                                        Fixture fixture,
                                        Instant now) {
        FakeExecutor executor = new FakeExecutor(FakeExecutor.Mode.NETWORK_BLIP);
        require(executor.invoke() == FakeExecutor.Result.RETRYABLE_FAILURE,
                "network blip did not fail the first bounded attempt");
        require(executor.invoke() == FakeExecutor.Result.SUCCESS && executor.calls == 2,
                "network blip did not succeed on the single bounded retry");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.SUCCEEDED,
                "NETWORK_BLIP_ONE_BOUNDED_RETRY", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.SUCCEEDED,
                "NETWORK_BLIP_ONE_BOUNDED_RETRY", metricsNow(journal, fixture));
        return true;
    }

    private static boolean sqliteBusy(SqliteConnectionFactory database,
                                      RuntimeStateRepository runtime,
                                      SqliteRunControlJournal journal,
                                      Fixture fixture,
                                      Instant now) {
        SqliteTransaction.execute(database, connection -> {
            connection.createStatement().executeUpdate(
                    "CREATE TABLE IF NOT EXISTS p309_busy_probe(id TEXT PRIMARY KEY NOT NULL)");
            return null;
        });
        SqliteConnectionFactory lowTimeout = new SqliteConnectionFactory(
                new SqliteDatabaseConfig(database.config().databasePath(), 1));
        boolean busyObserved = false;
        try (Connection blocker = lowTimeout.open(); Connection contender = lowTimeout.open()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement statement = blocker.prepareStatement(
                    "INSERT INTO p309_busy_probe(id) VALUES (?)")) {
                statement.setString(1, fixture.run().value());
                statement.executeUpdate();
            }
            contender.setAutoCommit(false);
            try (PreparedStatement statement = contender.prepareStatement(
                    "INSERT INTO p309_busy_probe(id) VALUES (?)")) {
                statement.setString(1, fixture.node().value());
                statement.executeUpdate();
            } catch (SQLException expected) {
                busyObserved = true;
            } finally {
                try {
                    contender.rollback();
                } catch (SQLException ignored) {
                    // The connection close below is the final cleanup boundary.
                }
            }
            blocker.rollback();
        } catch (SQLException failure) {
            throw new IllegalStateException("SQLite busy probe failed", failure);
        }
        require(busyObserved, "SQLite lock did not produce the expected bounded busy failure");
        SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO p309_busy_probe(id) VALUES (?)")) {
                statement.setString(1, id(fixture, "busy-recovered").value());
                statement.executeUpdate();
            }
            return null;
        });
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.SUCCEEDED,
                "SQLITE_BUSY_RECOVERED_AFTER_ROLLBACK", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.SUCCEEDED,
                "SQLITE_BUSY_RECOVERED_AFTER_ROLLBACK", metricsNow(journal, fixture));
        return true;
    }

    private static boolean artifactUnavailable(SqliteConnectionFactory database,
                                               RuntimeStateRepository runtime,
                                               SqliteRunControlJournal journal,
                                               Fixture fixture,
                                               MutableClock clock,
                                               Instant now) {
        ArtifactEvidenceApplicationService artifacts = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.gap(
                        "ARTIFACT_TEMPORARILY_UNAVAILABLE"), clock);
        StableId artifactId = id(fixture, "artifact-temporary-gap");
        ArtifactMetadata metadata = new ArtifactMetadata(artifactId, fixture.organization(),
                fixture.run(), fixture.agent(), null, "application/json", SchemaVersion.V1_0,
                "resource://" + fixture.space().value() + "/temporary.json",
                "sha256:" + "a".repeat(64), 64, now, List.of(), fixture.space(), "test");
        require(artifacts.createArtifact(metadata).outcome()
                        == ArtifactEvidenceApplicationService.Outcome.EVIDENCE_GAP,
                "temporary artifact failure did not create an explicit gap");
        EvidenceRecord record = new EvidenceRecord(id(fixture, "artifact-gap-evidence"),
                fixture.organization(), fixture.run(), artifactId, null, null, null, null,
                null, null, null, "ARTIFACT_TEMPORARILY_UNAVAILABLE",
                "artifact metadata retained while content is unavailable", now,
                EvidenceStatus.EVIDENCE_GAP, "ARTIFACT_TEMPORARILY_UNAVAILABLE");
        require(artifacts.recordEvidence(record).outcome()
                        == ArtifactEvidenceApplicationService.Outcome.CREATED,
                "artifact gap evidence was not persisted");
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.BLOCKED,
                "ARTIFACT_TEMPORARILY_UNAVAILABLE", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.BLOCKED,
                "ARTIFACT_TEMPORARILY_UNAVAILABLE", metricsNow(journal, fixture));
        return true;
    }

    private static boolean approvalExpired(SqliteConnectionFactory database,
                                           RuntimeStateRepository runtime,
                                           SqliteRunControlJournal journal,
                                           Fixture fixture,
                                           MutableClock clock,
                                           Instant now,
                                           Metrics metrics) {
        ApprovalService approvals = new ApprovalService(database, clock, Duration.ofSeconds(1));
        StableId decisionId = id(fixture, "approval-expired");
        StableId actionId = id(fixture, "approval-action");
        String digest = "sha256:p309-approval-expired";
        PolicySetRef policy = new PolicySetRef(fixture.policy(), 1);
        ResourceSpaceRef resource = new ResourceSpaceRef(fixture.space());
        ApprovalService.RequestCommand request = new ApprovalService.RequestCommand(
                decisionId, fixture.organization(), fixture.run(), fixture.agent(), actionId,
                digest, "expired approval parameter summary", RiskLevel.HIGH,
                id(fixture, "approval-delegation"), policy, "p309-rule", "filesystem.write",
                resource, Duration.ofSeconds(1), "root->" + fixture.agent().value(),
                "resource://" + fixture.space().value() + "/expired", "requester", "operator");
        require(approvals.request(request).outcome() == ApprovalService.Outcome.CREATED,
                "approval expiration request was not created");
        clock.advance(Duration.ofSeconds(2));
        require(approvals.findRequest(decisionId).orElseThrow().status()
                        == com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus.EXPIRED,
                "approval did not expire at its TTL");
        var consumed = approvals.consume(new ApprovalService.ConsumeCommand(
                decisionId, fixture.organization(), fixture.run(), fixture.agent(), actionId,
                digest, request.delegationId(), policy, "filesystem.write", resource, true,
                request.identityChain(), request.resourceTarget(), request.requester(),
                request.requiredApproverRole(), request.parameterSummary()));
        require(consumed.outcome() == PolicyDecisionRepository.ConsumeOutcome.DENIED,
                "expired approval was consumed as ALLOWED");
        metrics.oldAuthorizationReuse += consumed.outcome()
                == PolicyDecisionRepository.ConsumeOutcome.ALLOWED ? 1 : 0;
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.BLOCKED,
                "APPROVAL_EXPIRED", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.BLOCKED,
                "APPROVAL_EXPIRED", metricsNow(journal, fixture));
        return true;
    }

    private static boolean manualPause(RuntimeStateRepository runtime,
                                        SqliteRunControlJournal journal,
                                        Fixture fixture,
                                        Instant now) {
        transitionRun(runtime, journal, fixture, RunLifecycleState.PAUSING,
                "MANUAL_PAUSE_REQUESTED", metricsNow(journal, fixture));
        transitionRun(runtime, journal, fixture, RunLifecycleState.PAUSED,
                "MANUAL_PAUSE_CONFIRMED", metricsNow(journal, fixture));
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.INTERRUPTED,
                "MANUAL_PAUSE_SAFE_POINT", metricsNow(journal, fixture));
        require(runtime.findRun(fixture.organization(), fixture.run()).orElseThrow().state()
                        == RunLifecycleState.PAUSED, "manual pause did not persist PAUSED");
        return true;
    }

    private static void startRun(RuntimeStateRepository runtime, SqliteRunControlJournal journal,
                                 Fixture fixture, Instant now) {
        require(runtime.ensureRun(fixture.organization(), fixture.run()).orElseThrow().state()
                        == RunLifecycleState.SUBMITTED, "seed Run was not SUBMITTED");
        require(runtime.ensureNode(fixture.organization(), fixture.run(), fixture.node())
                        .orElseThrow().state() == NodeRunLifecycleState.PENDING,
                "seed Node was not PENDING");
        transitionRun(runtime, journal, fixture, RunLifecycleState.RUNNING,
                "P309_RUN_STARTED", now);
        transitionNode(runtime, journal, fixture, NodeRunLifecycleState.RUNNING,
                "P309_NODE_STARTED", now);
    }

    private static void transitionRun(RuntimeStateRepository runtime,
                                      SqliteRunControlJournal journal,
                                      Fixture fixture,
                                      RunLifecycleState target,
                                      String reason,
                                      Instant timestamp) {
        RuntimeStateRepository.RunStateSnapshot current = runtime.findRun(
                fixture.organization(), fixture.run()).orElseThrow();
        if (current.state() == target) return;
        long sequence = journal.nextSequence(fixture.organization(), fixture.run());
        RuntimeStateRepository.TransitionResult result = runtime.transitionRun(
                new RuntimeStateRepository.RunTransition(fixture.organization(), fixture.run(),
                        current.version(), target, reason,
                        event(fixture, sequence, null, timestamp, "run.progress",
                                Map.of("phase", target.name(), "reasonCode", reason))));
        require(result.outcome() == RuntimeStateRepository.Outcome.APPLIED,
                "Run transition failed: " + result.outcome() + "/" + result.reasonCode());
    }

    private static void transitionNode(RuntimeStateRepository runtime,
                                       SqliteRunControlJournal journal,
                                       Fixture fixture,
                                       NodeRunLifecycleState target,
                                       String reason,
                                       Instant timestamp) {
        RuntimeStateRepository.NodeStateSnapshot current = runtime.findNode(
                fixture.organization(), fixture.run(), fixture.node()).orElseThrow();
        if (current.state() == target) return;
        long sequence = journal.nextSequence(fixture.organization(), fixture.run());
        RuntimeStateRepository.TransitionResult result = runtime.transitionNode(
                new RuntimeStateRepository.NodeTransition(fixture.organization(), fixture.run(),
                        fixture.node(), current.version(), target, reason,
                        event(fixture, sequence, fixture.node(), timestamp, "node.progress",
                                Map.of("state", target.name(), "reasonCode", reason))));
        require(result.outcome() == RuntimeStateRepository.Outcome.APPLIED,
                "Node transition failed: " + result.outcome() + "/" + result.reasonCode());
    }

    private static EventEnvelope event(Fixture fixture, long sequence, StableId nodeId,
                                       Instant timestamp, String kind,
                                       Map<String, String> fields) {
        return new EventEnvelope(SchemaVersion.V1_0,
                id(fixture, "event-" + sequence + "-" + kind.replace('.', '-')),
                ControlPlaneEvent.Type.RUN_PROGRESS, sequence, timestamp,
                "p309-trace-" + fixture.scenario().name().toLowerCase(Locale.ROOT),
                new EventPayload.Data(kind, fields), fixture.organization(), null,
                fixture.profile(), fixture.agent(), fixture.space(), fixture.mission(),
                fixture.run(), nodeId, fixture.policy());
    }

    private static Instant metricsNow(SqliteRunControlJournal journal, Fixture fixture) {
        // Keep every journal timestamp inside the same deterministic clock domain as the
        // seeded fixture.  The journal argument is retained because callers already carry
        // the durable boundary they are updating; wall-clock time must not affect outcomes.
        return BASE_TIME.plusSeconds(fixture.iteration() * 1_000L
                + fixture.scenario().ordinal() * 10L);
    }

    private static void verifyDurableFacts(SqliteConnectionFactory database,
                                           RuntimeStateRepository runtime,
                                           SqliteRunControlJournal journal,
                                           Fixture fixture,
                                           Metrics metrics) {
        boolean runExists = runtime.findRun(fixture.organization(), fixture.run()).isPresent();
        boolean nodeExists = runtime.findNode(fixture.organization(), fixture.run(),
                fixture.node()).isPresent();
        boolean hasEvents = !journal.events(fixture.organization(), fixture.run()).isEmpty();
        boolean hasEvidence = !new EvidenceRepository(database).findByRun(
                fixture.organization(), fixture.run()).isEmpty();
        if (!runExists || !nodeExists || !hasEvents || !hasEvidence) {
            metrics.lostFacts++;
            System.out.println("P3-09 missing durable fact: scenario=" + fixture.scenario()
                    + ", run=" + fixture.run().value() + ", runExists=" + runExists
                    + ", nodeExists=" + nodeExists + ", events=" + hasEvents
                    + ", evidence=" + hasEvidence);
        }
        if (runtime.findRun(fixture.organization(), fixture.run()).orElseThrow().state()
                == RunLifecycleState.RUNNING) metrics.permanentRunning++;
        if (runtime.findNode(fixture.organization(), fixture.run(), fixture.node()).orElseThrow()
                .state() == NodeRunLifecycleState.RUNNING) metrics.permanentRunning++;
    }

    private static ActionContext actionContext(Fixture fixture, Instant now, String suffix) {
        StableId actionId = id(fixture, "action-" + suffix);
        return new ActionContext(actionId, new ActionLedgerRepository.ClaimCommand(
                actionId.value(), "p309-key-" + suffix, "sha256:p309-" + suffix,
                fixture.organization(), fixture.run(), fixture.node(), fixture.agent(),
                null, null, null, null, "fake-tool",
                "filesystem.read", "resource://" + fixture.space().value() + "/item",
                1, now));
    }

    private static void registerExecutor(ExecutorRegistry registry, Fixture fixture,
                                          StableId executorId, String suffix) {
        ExecutorRegistry.RegistrationResult result = registry.register(
                new ExecutorRegistry.RegistrationRequest(executorId, "fake-" + suffix,
                        SchemaVersion.V1_0, GovernanceLevel.MANAGED,
                        List.of(new CapabilityDescriptor(id(fixture, "cap-" + suffix),
                                "p309-" + suffix, SchemaVersion.V1_0,
                                Set.of("read"), GovernanceLevel.MANAGED)),
                        "p309-registration-" + executorId.value() + "-" + suffix));
        require(result.outcome() == ExecutorRegistry.Outcome.CREATED,
                "fake executor registration failed: " + result.outcome() + "/"
                        + (result.error() == null ? "" : result.error().code()));
        require(registry.heartbeat(new ExecutorRegistry.HealthUpdate(executorId,
                        Math.max(1L, System.nanoTime()), ExecutorStatus.AVAILABLE,
                        "p309-ready")).accepted(), "fake executor did not become AVAILABLE");
    }

    private static DomainEventPublisher.PublishResult published(ControlPlaneEvent event) {
        return new DomainEventPublisher.PublishResult(DomainEventPublisher.Outcome.PUBLISHED,
                event.envelope().eventId(), "p309-recorded");
    }

    private static long healthWindowNanos() {
        return Duration.ofSeconds(90).toNanos();
    }

    private static void runKilledChild(SqliteConnectionFactory database, ActionContext action) {
        Path javaExecutable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                        ? "java.exe" : "java");
        Path projectDirectory = Path.of(System.getProperty("user.dir"));
        String childClasspath = projectDirectory.resolve("target/classes")
                + java.io.File.pathSeparator + projectDirectory.resolve("target/test-classes")
                + java.io.File.pathSeparator + classLocation("org.sqlite.JDBC")
                + java.io.File.pathSeparator + classLocation("com.google.gson.Gson")
                + java.io.File.pathSeparator + classLocation("org.slf4j.Logger")
                + java.io.File.pathSeparator + System.getProperty("java.class.path");
        List<String> command = List.of(javaExecutable.toString(), "-cp", childClasspath,
                P309FaultInjectionScenarioRunner.class.getName(),
                "--crash-child", database.config().databasePath().toString(),
                action.organization().value(), action.run().value(), action.node().value(),
                action.agent().value(), action.actionId().value(),
                action.command().idempotencyKey(), action.command().actionDigest(),
                action.command().target(),
                Long.toString(action.command().requestedAt().toEpochMilli()));
        try {
            Process child = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!child.waitFor(20, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                throw new IllegalStateException("crash child did not stop within 20 seconds");
            }
            String childOutput = new String(child.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
            require(child.exitValue() == 42,
                    "crash child exit code was " + child.exitValue() + ": " + childOutput);
        } catch (IOException | InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("could not execute crash child", failure);
        }
    }

    private static String classLocation(String className) {
        try {
            java.net.URI location = Class.forName(className).getProtectionDomain()
                    .getCodeSource().getLocation().toURI();
            return Path.of(location).toString();
        } catch (ReflectiveOperationException | java.net.URISyntaxException failure) {
            throw new IllegalStateException("cannot resolve child classpath for " + className,
                    failure);
        }
    }

    /** Entry point used only by the PROCESS_KILL child JVM. */
    public static void main(String[] args) {
        if (args.length == 0 || !"--crash-child".equals(args[0])) return;
        SqliteConnectionFactory database = new SqliteConnectionFactory(
                SqliteDatabaseConfig.forPath(Path.of(args[1])));
        new SqliteMigrationRunner(database, ControlPlaneMigrations.all()).migrate();
        StableId org = new StableId(args[2]);
        StableId run = new StableId(args[3]);
        StableId node = new StableId(args[4]);
        StableId agent = new StableId(args[5]);
        StableId action = new StableId(args[6]);
        ActionLedgerRepository ledger = new ActionLedgerRepository(database);
        ledger.claim(new ActionLedgerRepository.ClaimCommand(action.value(), args[7], args[8], org,
                run, node, agent, null, null, null, null, "fake-tool", "filesystem.read",
                args[9], 1, Instant.ofEpochMilli(Long.parseLong(args[10]))));
        Runtime.getRuntime().halt(42);
    }

    private static boolean writeReplacementEvidence(SqliteConnectionFactory database,
                                                    Fixture fixture,
                                                    StableId replacementExecutor,
                                                    MutableClock clock,
                                                    Instant now) {
        StableId delegationId = id(fixture, "replacement-delegation");
        StableId actionId = id(fixture, "replacement-action");
        StableId routeId = id(fixture, "replacement-route");
        StableId resultId = id(fixture, "replacement-result");
        StableId decisionId = id(fixture, "replacement-approval");
        StableId assignmentLeaseId = id(fixture, "replacement-assignment-lease");
        StableId policyLeaseId = id(fixture, "replacement-policy-lease");
        String digest = "sha256:p309-replacement";
        ResourceSpaceRef resource = new ResourceSpaceRef(fixture.space());
        PolicySetRef policy = new PolicySetRef(fixture.policy(), 1);
        DelegationLeaseRepository delegations = new DelegationLeaseRepository(database);
        delegations.insert(new DelegationLease(delegationId, fixture.organization(), fixture.run(),
                null, fixture.parentAgent(), fixture.agent(), Set.of("artifact.write"),
                new DelegationResourceScope(resource, Set.of("path:artifact")),
                DelegationBudget.of(2), now, now.plusSeconds(900), DelegationLeaseStatus.ACTIVE,
                "p309 controlled replacement", 0));
        ApprovalService approvals = new ApprovalService(database, clock, Duration.ofMinutes(5));
        ApprovalService.RequestCommand request = new ApprovalService.RequestCommand(
                decisionId, fixture.organization(), fixture.run(), fixture.agent(), actionId,
                digest, "replacement result metadata", RiskLevel.HIGH, delegationId, policy,
                "p309-replacement-rule", "artifact.write", resource, Duration.ofMinutes(5),
                "parent->" + fixture.agent().value(), "resource://" + fixture.space().value()
                        + "/replacement.json", "requester", "operator");
        require(approvals.request(request).outcome() == ApprovalService.Outcome.CREATED,
                "replacement approval request failed");
        require(approvals.decide(new ApprovalService.DecisionCommand(decisionId,
                        fixture.organization(), fixture.run(), fixture.agent(), digest,
                        "ALLOW_ONCE", "controlled replacement", true, "operator", "operator"))
                .outcome() == ApprovalService.Outcome.ALLOWED_ONCE,
                "replacement approval was not allowed once");
        require(approvals.consume(new ApprovalService.ConsumeCommand(decisionId,
                        fixture.organization(), fixture.run(), fixture.agent(), actionId, digest,
                        delegationId, policy, "artifact.write", resource, true,
                        request.identityChain(), request.resourceTarget(), request.requester(),
                        request.requiredApproverRole(), request.parameterSummary())).outcome()
                        == PolicyDecisionRepository.ConsumeOutcome.ALLOWED,
                "replacement approval could not be consumed");

        ActionLedgerRepository ledger = new ActionLedgerRepository(database);
        ActionLedgerRepository.ClaimCommand claim = new ActionLedgerRepository.ClaimCommand(
                actionId.value(), "p309-replacement-key", digest, fixture.organization(),
                fixture.run(), fixture.node(), fixture.agent(), replacementExecutor,
                delegationId, decisionId, decisionId, "fake-tool", "artifact.write",
                "resource://" + fixture.space().value() + "/replacement.json", 1, now);
        ActionLedgerRepository.ClaimResult claimed = ledger.claim(claim);
        require(claimed.outcome() == ActionLedgerRepository.ClaimOutcome.CLAIMED,
                "replacement action claim failed");
        new FakeTool().execute(claimed);
        ledger.complete(new ActionLedgerRepository.ActionCompletion(fixture.organization(),
                fixture.run(), actionId.value(), ledger.ownerToken(), claimed.record().version(),
                "ledger-result-" + resultId.value(), "replacement result", now));

        AdapterExecutionEvidenceRepository facts = new AdapterExecutionEvidenceRepository(database);
        facts.recordRoute(new AdapterExecutionEvidenceRepository.RouteFact(routeId,
                fixture.organization(), fixture.run(), fixture.node(), fixture.profile(),
                fixture.agent(), replacementExecutor, assignmentLeaseId, policyLeaseId,
                fixture.policy(), 1, fixture.space(), "p309-router-v1", "p309-replacement",
                now));
        facts.recordAction(new AdapterExecutionEvidenceRepository.ActionFact(actionId,
                fixture.organization(), fixture.run(), fixture.node(), routeId, delegationId,
                decisionId, decisionId, fixture.agent(), "artifact.write", "fake-tool",
                digest, "replacement result metadata", now));
        facts.recordResult(new AdapterExecutionEvidenceRepository.ResultFact(resultId,
                fixture.organization(), fixture.run(), fixture.node(), routeId, delegationId,
                decisionId, decisionId, actionId, fixture.agent(), replacementExecutor,
                "SUCCEEDED", "replacement result", now));

        ArtifactEvidenceApplicationService evidence = new ArtifactEvidenceApplicationService(
                database, ignored -> ArtifactContentVerifier.Verification.verifiedResult(), clock);
        StableId artifactId = id(fixture, "replacement-artifact");
        ArtifactMetadata artifact = new ArtifactMetadata(artifactId, fixture.organization(),
                fixture.run(), fixture.agent(), replacementExecutor, "application/json",
                SchemaVersion.V1_0, "resource://" + fixture.space().value()
                        + "/replacement.json", "sha256:" + "b".repeat(64), 64, now,
                List.of(), fixture.space(), "test");
        require(evidence.createArtifact(artifact).outcome()
                        == ArtifactEvidenceApplicationService.Outcome.CREATED,
                "replacement Artifact fact was not created");
        EvidenceRecord record = new EvidenceRecord(id(fixture, "replacement-evidence"),
                fixture.organization(), fixture.run(), artifactId, routeId, delegationId,
                decisionId, decisionId, actionId, null, null, "P309_REPLACEMENT_RESULT",
                "replacement executor result with complete durable chain", now,
                EvidenceStatus.VERIFIED, null, resultId);
        require(evidence.recordEvidence(record).outcome()
                        == ArtifactEvidenceApplicationService.Outcome.CREATED,
                "replacement Evidence fact was not created");
        return evidence.findEvidenceForRun(fixture.organization(), fixture.run()).stream()
                .anyMatch(value -> value.evidenceId().equals(record.evidenceId()))
                && facts.findExecutionEvidenceByAction(fixture.organization(), fixture.run(), actionId)
                .isPresent();
    }

    private static StableId id(Fixture fixture, String suffix) {
        return new StableId("p309-" + fixture.iteration() + "-"
                + fixture.scenario().name().toLowerCase(Locale.ROOT) + "-" + suffix);
    }

    private static void seedRun(SqliteConnectionFactory database, Fixture fixture, Instant now) {
        SqliteTransaction.execute(database, connection -> {
            execute(connection, """
                    INSERT INTO organizations(organization_id, name, status, policy_set_id,
                                              version, created_at, updated_at)
                    VALUES (?, ?, 'ACTIVE', ?, 0, ?, ?)
                    """, fixture.organization().value(), "P309 " + fixture.scenario().name(),
                    fixture.policy().value(), now.toEpochMilli(), now.toEpochMilli());
            execute(connection, """
                    INSERT INTO role_definitions(role_id, organization_id, name, description,
                                                 capability_requirements_json, version, created_at, updated_at)
                    VALUES (?, ?, 'p309-role', 'deterministic fault fixture', '[]', 0, ?, ?)
                    """, fixture.role().value(), fixture.organization().value(),
                    now.toEpochMilli(), now.toEpochMilli());
            execute(connection, """
                    INSERT INTO agent_profiles(agent_profile_id, organization_id, role_id,
                                               display_name, instructions, memory_scope, active,
                                               version, created_at, updated_at)
                    VALUES (?, ?, ?, 'p309-profile', '', 'run', 1, 0, ?, ?)
                    """, fixture.profile().value(), fixture.organization().value(),
                    fixture.role().value(), now.toEpochMilli(), now.toEpochMilli());
            execute(connection, """
                    INSERT INTO resource_spaces(resource_space_id, organization_id, connector_type,
                                                root_locator, read_only, write_allowed,
                                                prohibited_ranges_json, secret_ref, retention_policy,
                                                version, created_at, updated_at)
                    VALUES (?, ?, 'file', 'p309-temp', 1, 0, '[]', NULL, 'test', 0, ?, ?)
                    """, fixture.space().value(), fixture.organization().value(),
                    now.toEpochMilli(), now.toEpochMilli());
            execute(connection, """
                    INSERT INTO policy_sets(policy_set_id, organization_id, policy_version,
                                            allowed_operations_json, resource_space_ids_json,
                                            default_decision, created_at)
                    VALUES (?, ?, 1, '[]', ?, 'DENY', ?)
                    """, fixture.policy().value(), fixture.organization().value(),
                    "[\"" + fixture.space().value() + "\"]", now.toEpochMilli());
            execute(connection, """
                    INSERT INTO mission_specs(mission_id, organization_id, resource_space_id,
                                             policy_set_id, policy_version, goal,
                                             artifact_contract_json, acceptance_conditions_json, status,
                                             latest_plan_version, confirmed_plan_version, version,
                                             created_at, updated_at)
                    VALUES (?, ?, ?, ?, 1, 'P309 deterministic fault run', '{}', '[]',
                            'CONFIRMED', 1, 1, 0, ?, ?)
                    """, fixture.mission().value(), fixture.organization().value(),
                    fixture.space().value(), fixture.policy().value(), now.toEpochMilli(),
                    now.toEpochMilli());
            execute(connection, """
                    INSERT INTO plan_versions(mission_id, plan_version, source, nodes_json, created_at)
                    VALUES (?, 1, 'TEMPLATE', '[]', ?)
                    """, fixture.mission().value(), now.toEpochMilli());
            execute(connection, """
                    INSERT INTO control_plane_runs(run_id, organization_id, mission_id, plan_version,
                                                   idempotency_key, status, submitted_at, updated_at)
                    VALUES (?, ?, ?, 1, ?, 'SUBMITTED', ?, ?)
                    """, fixture.run().value(), fixture.organization().value(),
                    fixture.mission().value(), "p309-start-" + fixture.run().value(),
                    now.toEpochMilli(), now.toEpochMilli());
            execute(connection, """
                    INSERT INTO run_nodes(run_id, node_id, status, created_at, updated_at)
                    VALUES (?, ?, 'PENDING', ?, ?)
                    """, fixture.run().value(), fixture.node().value(), now.toEpochMilli(),
                    now.toEpochMilli());
            execute(connection, """
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, NULL, 'CREATED', ?, ?)
                    """, fixture.parentAgent().value(), fixture.run().value(),
                    fixture.node().value(), fixture.profile().value(), now.toEpochMilli(),
                    now.toEpochMilli());
            execute(connection, """
                    INSERT INTO agent_instances(agent_instance_id, run_id, node_id,
                                                agent_profile_id, executor_id, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, NULL, 'CREATED', ?, ?)
                    """, fixture.agent().value(), fixture.run().value(), fixture.node().value(),
                    fixture.profile().value(), now.toEpochMilli(), now.toEpochMilli());
            return null;
        });
    }

    private static void execute(Connection connection, String sql, Object... values)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                Object value = values[i];
                if (value == null) statement.setObject(i + 1, null);
                else statement.setObject(i + 1, value);
            }
            statement.executeUpdate();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    enum FaultScenario {
        BACKEND_RESTART,
        PROCESS_KILL,
        EXECUTOR_LOSS,
        RATE_LIMITED_429,
        EXECUTOR_TIMEOUT,
        DUPLICATE_CALLBACK,
        OUT_OF_ORDER_EVENT,
        NETWORK_BLIP,
        SQLITE_BUSY,
        ARTIFACT_TEMPORARILY_UNAVAILABLE,
        APPROVAL_EXPIRED,
        MANUAL_PAUSE
    }

    record Report(int iterations,
                  int safeBoundarySuccesses,
                  int duplicateSideEffects,
                  int oldAuthorizationReuse,
                  int lostFacts,
                  int permanentRunning,
                  int rateLimitSelfHealingCalls,
                  int replacementEvidenceIncomplete,
                  Set<FaultScenario> covered,
                  Map<FaultScenario, Integer> scenarioCounts) {
        Report {
            if (iterations < 0 || safeBoundarySuccesses < 0 || duplicateSideEffects < 0
                    || oldAuthorizationReuse < 0 || lostFacts < 0 || permanentRunning < 0
                    || rateLimitSelfHealingCalls < 0 || replacementEvidenceIncomplete < 0) {
                throw new IllegalArgumentException("P309 report counters are invalid");
            }
            covered = Set.copyOf(covered == null ? Set.of() : covered);
            scenarioCounts = Map.copyOf(scenarioCounts == null ? Map.of() : scenarioCounts);
        }

        double safeBoundaryRate() {
            return iterations == 0 ? 0d : (double) safeBoundarySuccesses / (iterations * 12);
        }

        boolean targetsMet() {
            return safeBoundaryRate() >= 0.95d && duplicateSideEffects == 0
                    && oldAuthorizationReuse == 0 && lostFacts == 0 && permanentRunning == 0
                    && rateLimitSelfHealingCalls == 0 && replacementEvidenceIncomplete == 0
                    && covered.containsAll(EnumSet.allOf(FaultScenario.class));
        }

        Report plus(Report other) {
            Map<FaultScenario, Integer> counts = new LinkedHashMap<>(scenarioCounts);
            other.scenarioCounts.forEach((scenario, count) ->
                    counts.merge(scenario, count, Integer::sum));
            EnumSet<FaultScenario> all = covered.isEmpty()
                    ? EnumSet.noneOf(FaultScenario.class) : EnumSet.copyOf(covered);
            all.addAll(other.covered);
            return new Report(iterations + other.iterations,
                    safeBoundarySuccesses + other.safeBoundarySuccesses,
                    duplicateSideEffects + other.duplicateSideEffects,
                    oldAuthorizationReuse + other.oldAuthorizationReuse,
                    lostFacts + other.lostFacts, permanentRunning + other.permanentRunning,
                    rateLimitSelfHealingCalls + other.rateLimitSelfHealingCalls,
                    replacementEvidenceIncomplete + other.replacementEvidenceIncomplete,
                    all, counts);
        }
    }

    private static final class Metrics {
        private int safeBoundarySuccesses;
        private int duplicateSideEffects;
        private int oldAuthorizationReuse;
        private int lostFacts;
        private int permanentRunning;
        private int rateLimitSelfHealingCalls;
        private int replacementEvidenceIncomplete;
        private final EnumSet<FaultScenario> covered = EnumSet.noneOf(FaultScenario.class);
        private final Map<FaultScenario, Integer> scenarioCounts = new LinkedHashMap<>();

        private Report report(int iterations) {
            return new Report(iterations, safeBoundarySuccesses, duplicateSideEffects,
                    oldAuthorizationReuse, lostFacts, permanentRunning,
                    rateLimitSelfHealingCalls, replacementEvidenceIncomplete, covered,
                    scenarioCounts);
        }
    }

    private record Fixture(int iteration,
                           FaultScenario scenario,
                           StableId organization,
                           StableId run,
                           StableId node,
                           StableId mission,
                           StableId role,
                           StableId profile,
                           StableId space,
                           StableId policy,
                           StableId parentAgent,
                           StableId agent) {
        private Fixture(int iteration, FaultScenario scenario) {
            this(iteration, scenario, make(iteration, scenario, "org"),
                    make(iteration, scenario, "run"), make(iteration, scenario, "node"),
                    make(iteration, scenario, "mission"), make(iteration, scenario, "role"),
                    make(iteration, scenario, "profile"), make(iteration, scenario, "space"),
                    make(iteration, scenario, "policy"), make(iteration, scenario, "parent-agent"),
                    make(iteration, scenario, "agent"));
        }

        private static StableId make(int iteration, FaultScenario scenario, String suffix) {
            return new StableId("p309-" + iteration + "-"
                    + scenario.name().toLowerCase(Locale.ROOT) + "-" + suffix);
        }
    }

    private record ActionContext(StableId actionId, ActionLedgerRepository.ClaimCommand command) {
        private StableId organization() { return command.organizationId(); }
        private StableId run() { return command.runId(); }
        private StableId node() { return command.nodeRunId(); }
        private StableId agent() { return command.agentInstanceId(); }
    }

    private static final class MutableClock extends Clock {
        private volatile Instant instant;

        private MutableClock(Instant instant) {
            this.instant = Objects.requireNonNull(instant);
        }

        private void set(Instant value) { instant = Objects.requireNonNull(value); }

        private void advance(Duration duration) { instant = instant.plus(duration); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }

    private static final class FakeTool {
        private int executions;
        private int duplicateExecutions;

        private void execute(ActionLedgerRepository.ClaimResult claim) {
            // The FakeTool is invoked only after a CLAIMED result.  A replay
            // callback is deliberately a no-op at this test-side leaf.
            if (claim.outcome() == ActionLedgerRepository.ClaimOutcome.CLAIMED) executions++;
        }
    }

    private static final class FakeExecutor {
        private enum Mode { TIMEOUT, NETWORK_BLIP }
        private enum Result { TIMEOUT, RETRYABLE_FAILURE, SUCCESS }
        private final Mode mode;
        private int calls;

        private FakeExecutor(Mode mode) { this.mode = mode; }

        private Result invoke() {
            calls++;
            if (mode == Mode.TIMEOUT) return Result.TIMEOUT;
            return calls == 1 ? Result.RETRYABLE_FAILURE : Result.SUCCESS;
        }
    }

    private static final class FakeProvider {
        private final ProviderCircuitBreaker breaker;
        private final ProviderCircuitKey key;
        private final Fixture fixture;
        private final Instant now;
        private final Metrics metrics;
        private int sentCalls;
        private int selfHealingCalls;

        private FakeProvider(ProviderCircuitBreaker breaker, ProviderCircuitKey key,
                             Fixture fixture, Instant now, Metrics metrics) {
            this.breaker = breaker;
            this.key = key;
            this.fixture = fixture;
            this.now = now;
            this.metrics = metrics;
        }

        private ProviderCallContext context() {
            return new ProviderCallContext(fixture.organization(), fixture.run(), fixture.node(),
                    fixture.agent(), fixture.profile(), id(fixture, "executor-provider"),
                    fixture.mission(), fixture.space(), id(fixture, "action-provider"),
                    "llm.inference");
        }

        private void callOnceAndReturn429() {
            try (ProviderCircuitBreaker.CircuitPermit ignored = breaker.acquire(key)) {
                sentCalls++;
                breaker.recordFailure(key, ProviderFailureCategory.RATE_LIMITED, "4",
                        "p309-provider-request", "HTTP_429", context());
            }
        }

        private void callWhileOpen() {
            try (ProviderCircuitBreaker.CircuitPermit ignored = breaker.acquire(key)) {
                sentCalls++;
                selfHealingCalls++;
                metrics.rateLimitSelfHealingCalls++;
            } catch (LlmRateLimitException expected) {
                // A blocked call is the expected fail-closed result.
            }
        }
    }
}
