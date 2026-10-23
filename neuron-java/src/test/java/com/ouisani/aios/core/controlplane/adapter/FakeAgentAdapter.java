package com.ouisani.aios.core.controlplane.adapter;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Deterministic, thread-free fixture for the AgentAdapter Preview contract. */
final class FakeAgentAdapter implements AgentAdapter {

    static final StableId EXECUTOR_ID = new StableId("fake-executor");
    static final StableId CAPABILITY_ID = new StableId("fake-agent-run");

    private final boolean checkpointResume;
    private final AdapterDescription description;
    private final Map<StableId, StartRequest> startsByKey = new LinkedHashMap<>();
    private final Map<StableId, StartResult> startResultsByKey = new LinkedHashMap<>();
    private final Map<StableId, CancelRequest> cancelsByKey = new LinkedHashMap<>();
    private final Map<StableId, CancelResult> cancelResultsByKey = new LinkedHashMap<>();
    private final Map<StableId, CheckpointRequest> checkpointsByKey = new LinkedHashMap<>();
    private final Map<StableId, OperationResult> checkpointResultsByKey = new LinkedHashMap<>();
    private final Map<StableId, ResumeRequest> resumesByKey = new LinkedHashMap<>();
    private final Map<StableId, OperationResult> resumeResultsByKey = new LinkedHashMap<>();
    private final Map<StableId, RunState> runs = new LinkedHashMap<>();
    private final List<AdapterEvent> eventLog = new ArrayList<>();
    private long eventCounter;
    private Instant lastHealthAt = Instant.MIN;
    private AdapterHealth lastHealth;

    FakeAgentAdapter() {
        this(true);
    }

    FakeAgentAdapter(boolean checkpointResume) {
        this.checkpointResume = checkpointResume;
        Set<AgentAdapter.CapabilityFlag> flags = EnumSet.of(
                CapabilityFlag.EVENTS, CapabilityFlag.CANCEL);
        Set<String> operations = Set.of("start", "events", "cancel", "result");
        if (checkpointResume) {
            flags.add(CapabilityFlag.CHECKPOINT);
            flags.add(CapabilityFlag.RESUME);
            flags.add(CapabilityFlag.READ_ONLY_RESUME);
            operations = Set.of("start", "events", "cancel", "result", "checkpoint", "resume",
                    "resume.read_only");
        }
        CapabilityDescriptor capability = new CapabilityDescriptor(
                CAPABILITY_ID, "fake agent lifecycle", SchemaVersion.V1_0,
                operations, GovernanceLevel.MANAGED);
        description = new AdapterDescription(EXECUTOR_ID, "fake-agent", SchemaVersion.V1_0,
                List.of(capability), flags, new AdapterLimits(2, 64, 60_000),
                GovernanceLevel.MANAGED);
    }

    @Override
    public AdapterDescription describe() {
        return description;
    }

    @Override
    public AdapterHealth health(Instant observedAt) {
        Objects.requireNonNull(observedAt, "observedAt must not be null");
        if (lastHealth != null && observedAt.isBefore(lastHealthAt)) return lastHealth;
        lastHealthAt = observedAt;
        lastHealth = new AdapterHealth(HealthState.AVAILABLE, 0.25, observedAt, "fake-ready");
        return lastHealth;
    }

    @Override
    public StartResult start(StartRequest request) {
        Objects.requireNonNull(request, "start request must not be null");
        StartRequest previous = startsByKey.get(request.idempotencyKey());
        if (previous != null) {
            if (previous.equals(request)) return startResultsByKey.get(request.idempotencyKey());
            return conflict(request.runId(), "IDEMPOTENCY_CONFLICT", "start key was reused");
        }
        StartResult invalid = validateStart(request);
        startsByKey.put(request.idempotencyKey(), request);
        if (invalid != null) {
            startResultsByKey.put(request.idempotencyKey(), invalid);
            return invalid;
        }
        if (runs.containsKey(request.runId())) {
            StartResult result = conflict(request.runId(), "RUN_ALREADY_EXISTS", "run already started");
            startResultsByKey.put(request.idempotencyKey(), result);
            return result;
        }
        RunState run = new RunState(request);
        runs.put(request.runId(), run);
        run.state = AdapterRunState.STARTING;
        emit(run, "run-starting", null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
        run.state = AdapterRunState.RUNNING;
        emit(run, "run-running", null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
        StartResult result = new StartResult(OperationStatus.ACCEPTED, request.runId(),
                run.state, null);
        startResultsByKey.put(request.idempotencyKey(), result);
        return result;
    }

    @Override
    public List<AdapterEvent> events(EventCursor cursor) {
        Objects.requireNonNull(cursor, "event cursor must not be null");
        return eventLog.stream()
                .filter(event -> event.cursor().sequence() > cursor.sequence())
                .limit(description.limits().maxEventBatch())
                .toList();
    }

    @Override
    public CancelResult cancel(CancelRequest request) {
        Objects.requireNonNull(request, "cancel request must not be null");
        CancelRequest previous = cancelsByKey.get(request.idempotencyKey());
        if (previous != null) {
            if (previous.equals(request)) return cancelResultsByKey.get(request.idempotencyKey());
            return new CancelResult(OperationStatus.CONFLICT, request.runId(), false,
                    error("IDEMPOTENCY_CONFLICT", "cancel key was reused", false));
        }
        RunState run = runs.get(request.runId());
        CancelResult result;
        if (run == null) {
            result = new CancelResult(OperationStatus.NOT_FOUND, request.runId(), false,
                    error("RUN_NOT_FOUND", "run does not exist", false));
        } else if (run.state == AdapterRunState.CANCELLED) {
            result = new CancelResult(OperationStatus.ALREADY_DONE, request.runId(), true, null);
        } else if (run.state.terminal()) {
            result = new CancelResult(OperationStatus.ALREADY_DONE, request.runId(), false,
                    error("RUN_TERMINAL", "run is already terminal", false));
        } else {
            run.state = AdapterRunState.CANCELLING;
            emit(run, request.reason(), null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
            run.state = AdapterRunState.CANCELLED;
            emit(run, "cancelled", null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
            result = new CancelResult(OperationStatus.CONFIRMED, request.runId(), true, null);
        }
        cancelsByKey.put(request.idempotencyKey(), request);
        cancelResultsByKey.put(request.idempotencyKey(), result);
        return result;
    }

    @Override
    public OperationResult checkpoint(CheckpointRequest request) {
        Objects.requireNonNull(request, "checkpoint request must not be null");
        if (!checkpointResume) return unsupported(request.runId(), request.checkpointId());
        OperationResult previous = checkpointResultsByKey.get(request.idempotencyKey());
        CheckpointRequest previousRequest = checkpointsByKey.get(request.idempotencyKey());
        if (previous != null) {
            if (previousRequest.equals(request)) return previous;
            return rejectedOperation(request.runId(), request.checkpointId(),
                    "IDEMPOTENCY_CONFLICT", "checkpoint key was reused");
        }
        RunState run = runs.get(request.runId());
        OperationResult result;
        if (run == null) {
            result = rejectedOperation(request.runId(), request.checkpointId(),
                    "RUN_NOT_FOUND", "run does not exist");
        } else if (!run.request.lease().isValidAt(request.requestedAt())) {
            result = rejectedOperation(request.runId(), request.checkpointId(),
                    "LEASE_EXPIRED", "assignment lease is not valid");
        } else if (run.state.terminal()) {
            result = rejectedOperation(request.runId(), request.checkpointId(),
                    "RUN_TERMINAL", "run is already terminal");
        } else {
            run.checkpointId = request.checkpointId();
            emit(run, "checkpoint-created", null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
            result = new OperationResult(OperationStatus.CONFIRMED, request.runId(),
                    request.checkpointId(), null);
        }
        checkpointsByKey.put(request.idempotencyKey(), request);
        checkpointResultsByKey.put(request.idempotencyKey(), result);
        return result;
    }

    @Override
    public OperationResult resume(ResumeRequest request) {
        Objects.requireNonNull(request, "resume request must not be null");
        if (!checkpointResume) return unsupported(request.runId(), request.checkpointId());
        ResumeRequest previousRequest = resumesByKey.get(request.idempotencyKey());
        OperationResult previousResult = resumeResultsByKey.get(request.idempotencyKey());
        if (previousRequest != null) {
            if (previousRequest.equals(request)) return previousResult;
            return rejectedOperation(request.runId(), request.checkpointId(),
                    "IDEMPOTENCY_CONFLICT", "resume key was reused");
        }
        RunState run = runs.get(request.runId());
        if (run == null) {
            return rememberResume(request, rejectedOperation(request.runId(), request.checkpointId(),
                    "RUN_NOT_FOUND", "run does not exist"));
        }
        if (!run.request.lease().isValidAt(request.requestedAt())) {
            return rememberResume(request, rejectedOperation(request.runId(), request.checkpointId(),
                    "LEASE_EXPIRED", "assignment lease is not valid"));
        }
        if (!request.checkpointId().equals(run.checkpointId)) {
            return rememberResume(request, rejectedOperation(request.runId(), request.checkpointId(),
                    "CHECKPOINT_NOT_FOUND", "checkpoint does not belong to run"));
        }
        if (run.state == AdapterRunState.RUNNING) {
            return rememberResume(request, new OperationResult(OperationStatus.ALREADY_DONE,
                    request.runId(), request.checkpointId(), null));
        }
        if (!run.state.canTransitionTo(AdapterRunState.RUNNING)) {
            return rememberResume(request, rejectedOperation(request.runId(), request.checkpointId(),
                    "INVALID_STATE", "run cannot resume from current state"));
        }
        run.state = AdapterRunState.RUNNING;
        emit(run, "resumed", null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
        return rememberResume(request, new OperationResult(OperationStatus.CONFIRMED,
                request.runId(), request.checkpointId(), null));
    }

    @Override
    public AdapterResult result(StableId runId) {
        RunState run = runs.get(Objects.requireNonNull(runId, "run id must not be null"));
        if (run == null) {
            return new AdapterResult(runId, ResultStatus.REJECTED, "run not found",
                    List.of(), List.of(), error("RUN_NOT_FOUND", "run does not exist", false));
        }
        ResultStatus status = switch (run.state) {
            case STARTING, RUNNING, CANCELLING -> ResultStatus.RUNNING;
            case SUCCEEDED -> ResultStatus.SUCCEEDED;
            case CANCELLED -> ResultStatus.CANCELLED;
            case FAILED -> ResultStatus.FAILED;
            case REJECTED -> ResultStatus.REJECTED;
        };
        return new AdapterResult(run.request.runId(), status, run.state.name().toLowerCase(),
                List.of(), List.of(), null);
    }

    void completeSuccessfully(StableId runId) {
        RunState run = requireRun(runId);
        if (!run.state.canTransitionTo(AdapterRunState.SUCCEEDED)) {
            throw new IllegalStateException("run cannot complete from current state");
        }
        run.state = AdapterRunState.SUCCEEDED;
        emit(run, "succeeded", null, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
    }

    void emitAction(StableId runId, ActionRequest action) {
        RunState run = requireRun(runId);
        emit(run, "action-requested", action, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED);
    }

    private StartResult validateStart(StartRequest request) {
        if (!request.lease().isValidAt(request.requestedAt())) {
            return rejectedStart(request.runId(), "LEASE_EXPIRED", "assignment lease is not valid");
        }
        if (!request.lease().runId().equals(request.runId())) {
            return rejectedStart(request.runId(), "LEASE_RUN_MISMATCH", "lease belongs to another run");
        }
        if (!request.assignment().executorId().equals(EXECUTOR_ID)
                || !request.agentInstance().executorId().equals(EXECUTOR_ID)) {
            return rejectedStart(request.runId(), "EXECUTOR_MISMATCH", "request targets another executor");
        }
        if (!request.assignment().isValidAt(request.requestedAt())) {
            return rejectedStart(request.runId(), "ASSIGNMENT_NOT_VALID", "assignment is not valid");
        }
        if (!request.agentInstance().runId().equals(request.runId())) {
            return rejectedStart(request.runId(), "AGENT_RUN_MISMATCH", "agent instance belongs to another run");
        }
        return null;
    }

    private void emit(RunState run, String message, ActionRequest action,
                      ControlPlaneEvent.Type type) {
        long sequence = ++run.sequence;
        StableId eventId = new StableId("fake-event-" + (++eventCounter));
        EventEnvelope envelope = new EventEnvelope(
                SchemaVersion.V1_0, eventId, type, sequence,
                run.request.requestedAt().plusNanos(sequence),
                "trace-" + run.request.runId().value(),
                new EventPayload.Data("ADAPTER_STATE", Map.of(
                        "state", run.state.name(), "message", message)),
                run.request.assignment().organizationId(), EXECUTOR_ID,
                run.request.agentInstance().agentProfileId(),
                run.request.agentInstance().agentInstanceId(),
                run.request.resourceScope().resourceSpace().resourceSpaceId(),
                null, run.request.runId(), null, null);
        eventLog.add(new AdapterEvent(new EventCursor(sequence, eventId.value()), envelope,
                run.state, message, action));
    }

    private OperationResult rememberResume(ResumeRequest request, OperationResult result) {
        resumesByKey.put(request.idempotencyKey(), request);
        resumeResultsByKey.put(request.idempotencyKey(), result);
        return result;
    }

    private RunState requireRun(StableId runId) {
        RunState run = runs.get(Objects.requireNonNull(runId, "run id must not be null"));
        if (run == null) throw new IllegalArgumentException("run does not exist");
        return run;
    }

    private static StartResult rejectedStart(StableId runId, String code, String message) {
        return new StartResult(OperationStatus.REJECTED, runId, AdapterRunState.REJECTED,
                error(code, message, false));
    }

    private static StartResult conflict(StableId runId, String code, String message) {
        return new StartResult(OperationStatus.CONFLICT, runId, AdapterRunState.REJECTED,
                error(code, message, false));
    }

    private static OperationResult unsupported(StableId runId, StableId referenceId) {
        return rejectedOperation(runId, referenceId, "UNSUPPORTED_CAPABILITY",
                "adapter did not declare this capability");
    }

    private static OperationResult rejectedOperation(StableId runId, StableId referenceId,
                                                     String code, String message) {
        return new OperationResult(OperationStatus.REJECTED, runId, referenceId,
                error(code, message, false));
    }

    private static AgentAdapter.StructuredError error(String code, String message,
                                                       boolean retryable) {
        return new AgentAdapter.StructuredError(code, message, retryable, Map.of());
    }

    private static final class RunState {
        private final StartRequest request;
        private AdapterRunState state;
        private long sequence;
        private StableId checkpointId;

        private RunState(StartRequest request) {
            this.request = request;
        }
    }
}
