package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityRequirement;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.AgentProfile;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.organization.Organization;
import com.ouisani.aios.core.controlplane.domain.organization.OrganizationStatus;
import com.ouisani.aios.core.controlplane.domain.organization.RoleDefinition;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteDatabaseConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline application-boundary tests using deterministic adapter doubles. */
class ExecutorRunCoordinatorTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final StableId ORGANIZATION_ID = new StableId("org-alpha");
    private static final StableId PROFILE_ID = new StableId("profile-researcher");
    private static final StableId ROLE_ID = new StableId("role-researcher");
    private static final StableId CAPABILITY_ID = new StableId("agent-lifecycle");

    @TempDir
    java.nio.file.Path tempDir;

    private final Map<StableId, DeterministicAdapter> adapters = new HashMap<>();
    private final List<ControlPlaneEvent> publishedEvents = new ArrayList<>();
    private RecordingMissionGateway missions;
    private ExecutorRegistry registry;
    private ExecutorRunCoordinator coordinator;

    @BeforeEach
    void setUp() {
        DomainEventPublisher publisher = event -> {
            publishedEvents.add(event);
            return new DomainEventPublisher.PublishResult(
                    DomainEventPublisher.Outcome.PUBLISHED, event.envelope().eventId(), "");
        };
        registry = new ExecutorRegistry(
                new SqliteConnectionFactory(SqliteDatabaseConfig.forPath(
                        tempDir.resolve("control-plane.sqlite3"))),
                publisher,
                Clock.fixed(NOW, ZoneOffset.UTC));
        missions = new RecordingMissionGateway();
        coordinator = new ExecutorRunCoordinator(
                registry,
                executorId -> Optional.ofNullable(adapters.get(executorId)),
                missions,
                publisher,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void sameProfileCanRunOnTwoCompatibleExecutorImplementations() {
        StableId executorA = new StableId("executor-a");
        StableId executorB = new StableId("executor-b");
        register(executorA, "adapter-a");
        register(executorB, "adapter-b");

        DeterministicAdapter adapterA = adapter(executorA, "adapter-a");
        DeterministicAdapter adapterB = adapter(executorB, "adapter-b");

        ExecutorRunCoordinator.StartOutcome startA = coordinator.start(command(
                "start-a", "run-a", executorA, "assignment-a"));
        ExecutorRunCoordinator.StartOutcome startB = coordinator.start(command(
                "start-b", "run-b", executorB, "assignment-b"));

        assertEquals(ExecutorRunCoordinator.Outcome.STARTED, startA.outcome());
        assertEquals(ExecutorRunCoordinator.Outcome.STARTED, startB.outcome());
        assertEquals(PROFILE_ID, startA.handle().agentProfileId());
        assertEquals(PROFILE_ID, startB.handle().agentProfileId());
        assertEquals(executorA, startA.handle().executorId());
        assertEquals(executorB, startB.handle().executorId());
        assertEquals(1, adapterA.startCount);
        assertEquals(1, adapterB.startCount);
        assertEquals(2, missions.starts.size());
        assertTrue(publishedEvents.stream().anyMatch(event ->
                event.envelope().type() == ControlPlaneEvent.Type.ASSIGNMENT_CREATED));
    }

    @Test
    void unavailableExecutorAndCapabilityMismatchAreRejectedBeforeAdapterStart() {
        StableId executor = new StableId("executor-unavailable");
        register(executor, "adapter-unavailable");
        DeterministicAdapter adapter = adapter(executor, "adapter-unavailable");
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                executor, 2L, ExecutorStatus.QUARANTINED, "health-check-failed"));

        ExecutorRunCoordinator.StartOutcome unavailable = coordinator.start(
                command("start-unavailable", "run-unavailable", executor, "assignment-unavailable"));
        assertEquals(ExecutorRunCoordinator.Outcome.REJECTED, unavailable.outcome());
        assertEquals("executor_not_assignable", unavailable.error().code());
        assertEquals(0, adapter.startCount);

        StableId healthyExecutor = new StableId("executor-capability");
        register(healthyExecutor, "adapter-capability");
        DeterministicAdapter healthyAdapter = adapter(healthyExecutor, "adapter-capability");
        RoleDefinition incompatibleRole = new RoleDefinition(
                ROLE_ID, ORGANIZATION_ID, "researcher", "",
                List.of(new CapabilityRequirement(new StableId("missing-capability"),
                        SchemaVersion.V1_0, Set.of("start"), GovernanceLevel.MANAGED)));
        ExecutorRunCoordinator.StartOutcome capability = coordinator.start(
                command("start-capability", "run-capability", healthyExecutor,
                        "assignment-capability", incompatibleRole));
        assertEquals(ExecutorRunCoordinator.Outcome.REJECTED, capability.outcome());
        assertEquals("capability_not_satisfied", capability.error().code());
        assertEquals(0, healthyAdapter.startCount);
    }

    @Test
    void coordinatorReturnsOnlyTheRequestedRunsEvents() {
        StableId executor = new StableId("executor-event-scope");
        register(executor, "adapter-event-scope");
        DeterministicAdapter adapter = adapter(executor, "adapter-event-scope");

        ExecutorRunCoordinator.RunStartCommand first = command(
                "start-event-a", "run-event-a", executor, "assignment-event-a");
        ExecutorRunCoordinator.RunStartCommand second = command(
                "start-event-b", "run-event-b", executor, "assignment-event-b");
        assertEquals(ExecutorRunCoordinator.Outcome.STARTED, coordinator.start(first).outcome());
        assertEquals(ExecutorRunCoordinator.Outcome.STARTED, coordinator.start(second).outcome());

        ExecutorRunCoordinator.EventsOutcome firstEvents = coordinator.events(
                new ExecutorRunCoordinator.RunQuery(ORGANIZATION_ID, first.runId()),
                AgentAdapter.EventCursor.initial());
        ExecutorRunCoordinator.EventsOutcome secondEvents = coordinator.events(
                new ExecutorRunCoordinator.RunQuery(ORGANIZATION_ID, second.runId()),
                AgentAdapter.EventCursor.initial());
        assertFalse(firstEvents.events().isEmpty());
        assertFalse(secondEvents.events().isEmpty());
        assertTrue(firstEvents.events().stream().allMatch(event ->
                first.runId().equals(event.envelope().runId())));
        assertTrue(secondEvents.events().stream().allMatch(event ->
                second.runId().equals(event.envelope().runId())));
        assertTrue(adapter.events(AgentAdapter.EventCursor.initial()).size()
                > firstEvents.events().size());
    }

    @Test
    void startCancelAndAcceptanceUseRunScopedIdentityAndIdempotency() {
        StableId executor = new StableId("executor-lifecycle");
        register(executor, "adapter-lifecycle");
        DeterministicAdapter adapter = adapter(executor, "adapter-lifecycle");
        ExecutorRunCoordinator.RunStartCommand command = command(
                "start-lifecycle", "run-lifecycle", executor, "assignment-lifecycle");

        ExecutorRunCoordinator.StartOutcome started = coordinator.start(command);
        ExecutorRunCoordinator.StartOutcome repeated = coordinator.start(command);
        assertEquals(ExecutorRunCoordinator.Outcome.STARTED, started.outcome());
        assertEquals(ExecutorRunCoordinator.Outcome.IDEMPOTENT, repeated.outcome());
        assertEquals(1, adapter.startCount);

        ExecutorRunCoordinator.StartOutcome conflicting = coordinator.start(command(
                "start-lifecycle", "run-other", executor, "assignment-other"));
        assertEquals(ExecutorRunCoordinator.Outcome.CONFLICT, conflicting.outcome());

        ExecutorRunCoordinator.ResultOutcome wrongOwner = coordinator.result(
                new ExecutorRunCoordinator.RunQuery(new StableId("other-org"),
                        command.runId()));
        assertEquals(ExecutorRunCoordinator.Outcome.NOT_FOUND, wrongOwner.outcome());

        ExecutorRunCoordinator.CancelOutcome cancelled = coordinator.cancel(
                new ExecutorRunCoordinator.CancelCommand(new StableId("cancel-1"),
                        ORGANIZATION_ID, command.runId(), "user-requested", NOW));
        assertEquals(ExecutorRunCoordinator.Outcome.ACCEPTED, cancelled.outcome());
        assertTrue(cancelled.adapterResult().confirmed());
        ExecutorRunCoordinator.CancelOutcome repeatedCancel = coordinator.cancel(
                new ExecutorRunCoordinator.CancelCommand(new StableId("cancel-1"),
                        ORGANIZATION_ID, command.runId(), "user-requested", NOW));
        assertEquals(ExecutorRunCoordinator.Outcome.IDEMPOTENT, repeatedCancel.outcome());
        assertEquals(cancelled.adapterResult(), repeatedCancel.adapterResult());

        ExecutorRunCoordinator.AcceptanceOutcome beforeSuccess = coordinator.accept(
                new ExecutorRunCoordinator.AcceptanceCommand(new StableId("accept-1"),
                        ORGANIZATION_ID, command.runId(), "accepted", NOW));
        assertEquals(ExecutorRunCoordinator.Outcome.REJECTED, beforeSuccess.outcome());

        // A separate run demonstrates acceptance without weakening cancellation semantics.
        ExecutorRunCoordinator.RunStartCommand successCommand = command(
                "start-success", "run-success", executor, "assignment-success");
        coordinator.start(successCommand);
        adapter.complete(successCommand.runId());
        ExecutorRunCoordinator.AcceptanceOutcome accepted = coordinator.accept(
                new ExecutorRunCoordinator.AcceptanceCommand(new StableId("accept-success"),
                        ORGANIZATION_ID, successCommand.runId(), "verified output", NOW));
        assertEquals(ExecutorRunCoordinator.Outcome.ACCEPTED, accepted.outcome());
        ExecutorRunCoordinator.AcceptanceOutcome repeatedAcceptance = coordinator.accept(
                new ExecutorRunCoordinator.AcceptanceCommand(new StableId("accept-success"),
                        ORGANIZATION_ID, successCommand.runId(), "verified output", NOW));
        assertEquals(ExecutorRunCoordinator.Outcome.IDEMPOTENT, repeatedAcceptance.outcome());
        assertEquals(1, missions.acceptances.size());
    }

    @Test
    void expiredAssignmentIsRejectedAndNoMissionOrAdapterIsStarted() {
        StableId executor = new StableId("executor-expired");
        register(executor, "adapter-expired");
        DeterministicAdapter adapter = adapter(executor, "adapter-expired");
        ExecutorAssignment expired = new ExecutorAssignment(
                new StableId("assignment-expired"), ORGANIZATION_ID, PROFILE_ID, executor,
                1, NOW.minusSeconds(30), NOW.minusSeconds(1));
        ExecutorRunCoordinator.StartOutcome outcome = coordinator.start(
                command("start-expired", "run-expired", executor, expired,
                        baseRole(), NOW));
        assertEquals(ExecutorRunCoordinator.Outcome.REJECTED, outcome.outcome());
        assertEquals("assignment_expired", outcome.error().code());
        assertEquals(0, adapter.startCount);
        assertTrue(missions.starts.isEmpty());
    }

    private void register(StableId executorId, String adapterType) {
        CapabilityDescriptor capability = capability();
        registry.register(new ExecutorRegistry.RegistrationRequest(
                executorId, adapterType, SchemaVersion.V1_0, GovernanceLevel.MANAGED,
                List.of(capability), "registration-" + executorId.value()));
        registry.heartbeat(new ExecutorRegistry.HealthUpdate(
                executorId, 1L, ExecutorStatus.AVAILABLE, "ready"));
    }

    private DeterministicAdapter adapter(StableId executorId, String adapterType) {
        DeterministicAdapter adapter = new DeterministicAdapter(executorId, adapterType);
        adapters.put(executorId, adapter);
        return adapter;
    }

    private ExecutorRunCoordinator.RunStartCommand command(
            String startKey, String runId, StableId executorId, String assignmentId) {
        return command(startKey, runId, executorId,
                new ExecutorAssignment(new StableId(assignmentId), ORGANIZATION_ID, PROFILE_ID,
                        executorId, 1, NOW.minusSeconds(1), NOW.plusSeconds(120)),
                baseRole(), NOW);
    }

    private ExecutorRunCoordinator.RunStartCommand command(
            String startKey, String runId, StableId executorId, String assignmentId,
            RoleDefinition role) {
        return command(startKey, runId, executorId,
                new ExecutorAssignment(new StableId(assignmentId), ORGANIZATION_ID, PROFILE_ID,
                        executorId, 1, NOW.minusSeconds(1), NOW.plusSeconds(120)), role, NOW);
    }

    private ExecutorRunCoordinator.RunStartCommand command(
            String startKey, String runId, StableId executorId,
            ExecutorAssignment assignment, RoleDefinition role, Instant requestedAt) {
        return new ExecutorRunCoordinator.RunStartCommand(
                new StableId(startKey), new StableId(runId), new StableId("agent-" + runId),
                new StableId("lease-" + runId), organization(), profile(), role, assignment,
                new AgentAdapter.ResourceScope(new ResourceSpaceRef("space-" + executorId.value()),
                        new PolicySetRef("policy-" + executorId.value(), 1), Set.of("run")),
                new AgentAdapter.Budget(60_000, 10, 1_000_000), Map.of("prompt", "hello"),
                "run " + runId, "trace-" + runId, java.time.Duration.ofSeconds(30), requestedAt);
    }

    private static Organization organization() {
        return new Organization(ORGANIZATION_ID, "Alpha", OrganizationStatus.ACTIVE);
    }

    private static AgentProfile profile() {
        return new AgentProfile(PROFILE_ID, ORGANIZATION_ID, ROLE_ID,
                "Researcher", "", "mission", true);
    }

    private static RoleDefinition baseRole() {
        return new RoleDefinition(ROLE_ID, ORGANIZATION_ID, "researcher", "",
                List.of(new CapabilityRequirement(CAPABILITY_ID, SchemaVersion.V1_0,
                        Set.of("start", "events", "cancel", "result"), GovernanceLevel.MANAGED)));
    }

    private static CapabilityDescriptor capability() {
        return new CapabilityDescriptor(CAPABILITY_ID, "agent lifecycle", SchemaVersion.V1_0,
                Set.of("start", "events", "cancel", "result"), GovernanceLevel.MANAGED);
    }

    private static final class RecordingMissionGateway implements MissionGateway {
        private final List<MissionStart> starts = new ArrayList<>();
        private final List<RunObservation> observations = new ArrayList<>();
        private final List<RunAcceptance> acceptances = new ArrayList<>();

        @Override
        public MissionLink ensureForRun(MissionStart request) {
            starts.add(request);
            return new MissionLink(new StableId("mission-" + request.runId().value()));
        }

        @Override
        public void observeRun(RunObservation observation) {
            observations.add(observation);
        }

        @Override
        public void accept(RunAcceptance acceptance) {
            acceptances.add(acceptance);
        }
    }

    private static final class DeterministicAdapter implements AgentAdapter {
        private final StableId executorId;
        private final AdapterDescription description;
        private final Map<StableId, StartRequest> starts = new HashMap<>();
        private final Map<StableId, StartResult> startResults = new HashMap<>();
        private final Map<StableId, CancelResult> cancelResults = new HashMap<>();
        private final Map<StableId, RunData> runs = new HashMap<>();
        private final List<AdapterEvent> eventLog = new ArrayList<>();
        private int startCount;
        private long sequence;

        private DeterministicAdapter(StableId executorId, String adapterType) {
            this.executorId = executorId;
            CapabilityDescriptor capability = capability();
            description = new AdapterDescription(executorId, adapterType, SchemaVersion.V1_0,
                    List.of(capability), EnumSet.of(CapabilityFlag.EVENTS, CapabilityFlag.CANCEL),
                    new AdapterLimits(2, 64, 60_000), GovernanceLevel.MANAGED);
        }

        @Override
        public AdapterDescription describe() {
            return description;
        }

        @Override
        public AdapterHealth health(Instant observedAt) {
            return new AdapterHealth(HealthState.AVAILABLE, 0.25, observedAt, "ready");
        }

        @Override
        public StartResult start(StartRequest request) {
            StartResult previous = startResults.get(request.idempotencyKey());
            if (previous != null) return previous;
            starts.put(request.idempotencyKey(), request);
            startCount++;
            RunData run = new RunData(request);
            runs.put(request.runId(), run);
            emit(run, "running");
            StartResult result = new StartResult(OperationStatus.ACCEPTED, request.runId(),
                    AdapterRunState.RUNNING, null);
            startResults.put(request.idempotencyKey(), result);
            return result;
        }

        @Override
        public List<AdapterEvent> events(EventCursor cursor) {
            return eventLog.stream()
                    .filter(event -> event.cursor().sequence() > cursor.sequence())
                    .toList();
        }

        @Override
        public CancelResult cancel(CancelRequest request) {
            CancelResult previous = cancelResults.get(request.idempotencyKey());
            if (previous != null) return previous;
            RunData run = runs.get(request.runId());
            if (run == null) {
                return new CancelResult(OperationStatus.NOT_FOUND, request.runId(), false,
                        error("run_not_found", "run not found"));
            }
            run.state = AdapterRunState.CANCELLED;
            emit(run, "cancelled");
            CancelResult result = new CancelResult(OperationStatus.CONFIRMED,
                    request.runId(), true, null);
            cancelResults.put(request.idempotencyKey(), result);
            return result;
        }

        @Override
        public OperationResult checkpoint(CheckpointRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(),
                    request.checkpointId(), error("checkpoint_unsupported", "unsupported"));
        }

        @Override
        public OperationResult resume(ResumeRequest request) {
            return new OperationResult(OperationStatus.REJECTED, request.runId(),
                    request.checkpointId(), error("resume_unsupported", "unsupported"));
        }

        @Override
        public AdapterResult result(StableId runId) {
            RunData run = runs.get(runId);
            if (run == null) {
                return new AdapterResult(runId, ResultStatus.REJECTED, "not found",
                        List.of(), List.of(), error("run_not_found", "run not found"));
            }
            ResultStatus status = switch (run.state) {
                case STARTING, RUNNING, CANCELLING -> ResultStatus.RUNNING;
                case SUCCEEDED -> ResultStatus.SUCCEEDED;
                case CANCELLED -> ResultStatus.CANCELLED;
                case FAILED -> ResultStatus.FAILED;
                case REJECTED -> ResultStatus.REJECTED;
            };
            return new AdapterResult(runId, status, run.state.name(),
                    List.of(), List.of(), null);
        }

        private void complete(StableId runId) {
            RunData run = runs.get(runId);
            assertNotNull(run);
            run.state = AdapterRunState.SUCCEEDED;
            emit(run, "succeeded");
        }

        private void emit(RunData run, String message) {
            long eventSequence = ++run.sequence;
            StableId eventId = new StableId("adapter-event-" + executorId.value()
                    + "-" + run.request.runId().value() + "-" + (++sequence));
            EventEnvelope envelope = new EventEnvelope(
                    SchemaVersion.V1_0, eventId, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                    eventSequence, run.request.requestedAt().plusSeconds(eventSequence),
                    "trace-" + run.request.runId().value(),
                    new EventPayload.Data("agent.lifecycle", Map.of("message", message)),
                    run.request.assignment().organizationId(), executorId,
                    run.request.agentInstance().agentProfileId(),
                    run.request.agentInstance().agentInstanceId(),
                    run.request.resourceScope().resourceSpace().resourceSpaceId(),
                    null, run.request.runId(), null,
                    run.request.resourceScope().policySet().policySetId());
            eventLog.add(new AdapterEvent(new EventCursor(eventSequence, eventId.value()),
                    envelope, run.state, message, null));
        }

        private static StructuredError error(String code, String message) {
            return new StructuredError(code, message, false, Map.of());
        }

        private static final class RunData {
            private final StartRequest request;
            private AdapterRunState state = AdapterRunState.STARTING;
            private long sequence;

            private RunData(StartRequest request) {
                this.request = request;
            }
        }
    }
}
