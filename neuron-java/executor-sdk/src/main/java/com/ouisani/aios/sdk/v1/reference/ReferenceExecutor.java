package com.ouisani.aios.sdk.v1.reference;

import com.ouisani.aios.sdk.v1.ActionRequest;
import com.ouisani.aios.sdk.v1.ActionResult;
import com.ouisani.aios.sdk.v1.AgentEvent;
import com.ouisani.aios.sdk.v1.AgentInstance;
import com.ouisani.aios.sdk.v1.AgentResult;
import com.ouisani.aios.sdk.v1.Assignment;
import com.ouisani.aios.sdk.v1.Budget;
import com.ouisani.aios.sdk.v1.Cancellation;
import com.ouisani.aios.sdk.v1.EventCursor;
import com.ouisani.aios.sdk.v1.ExecutionLease;
import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.GovernanceDeclaration;
import com.ouisani.aios.sdk.v1.GovernanceLevel;
import com.ouisani.aios.sdk.v1.HealthState;
import com.ouisani.aios.sdk.v1.OperationSemantics;
import com.ouisani.aios.sdk.v1.OperationStatus;
import com.ouisani.aios.sdk.v1.ResourceScope;
import com.ouisani.aios.sdk.v1.RunState;
import com.ouisani.aios.sdk.v1.RunnerContext;
import com.ouisani.aios.sdk.v1.RunnerHealth;
import com.ouisani.aios.sdk.v1.RunnerLimits;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StructuredError;
import com.ouisani.aios.sdk.v1.StableId;
import com.ouisani.aios.sdk.v1.AgentResult.ArtifactRef;
import com.ouisani.aios.sdk.v1.AgentResult.BudgetReport;
import com.ouisani.aios.sdk.v1.AgentResult.EvidenceRef;
import com.ouisani.aios.sdk.v1.AgentResult.Usage;
import com.ouisani.aios.sdk.v1.spi.ActionClient;
import com.ouisani.aios.sdk.v1.spi.AgentRunner;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Small in-process reference implementation for SDK conformance tests and examples.
 * It creates no threads, calls no network, and has no access to Neuron's internal registry or tools.
 */
public final class ReferenceExecutor implements AgentRunner {
    private final ExecutorDescriptor descriptor;
    private final ActionClient actionClient;
    private final Map<RunKey, StartedRun> runs = new HashMap<>();
    private final Map<CancelKey, Cancellation.Ack> cancelAcks = new HashMap<>();

    public ReferenceExecutor(ExecutorDescriptor descriptor, ActionClient actionClient) {
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor must not be null");
        if (!descriptor.protocolVersion().isV1()) throw new IllegalArgumentException("reference executor requires v1");
        if (descriptor.flags().contains(ExecutorDescriptor.CapabilityFlag.CHECKPOINT)
                || descriptor.flags().contains(ExecutorDescriptor.CapabilityFlag.RESUME)) {
            throw new IllegalArgumentException("reference executor does not implement checkpoint/resume");
        }
        this.actionClient = actionClient;
    }

    /** Returns a deterministic, local text-processing reference descriptor. */
    public static ReferenceExecutor text(String executorId) {
        StableId id = new StableId(executorId);
        CapabilityDescriptorFactory capability = new CapabilityDescriptorFactory();
        return new ReferenceExecutor(new ExecutorDescriptor(
                id,
                "java-reference-text",
                SchemaVersion.V1_0,
                List.of(capability.value()),
                EnumSet.of(ExecutorDescriptor.CapabilityFlag.EVENTS,
                        ExecutorDescriptor.CapabilityFlag.CANCEL,
                        ExecutorDescriptor.CapabilityFlag.SAFE_POINT),
                new RunnerLimits(4, 64, 300_000),
                defaultSemantics(),
                GovernanceDeclaration.unverified(GovernanceLevel.MANAGED, Set.of(
                        GovernanceDeclaration.EvidenceCode.IDENTITY_BOUND,
                        GovernanceDeclaration.EvidenceCode.EVENTS_OBSERVED,
                        GovernanceDeclaration.EvidenceCode.RESULT_BOUND,
                        GovernanceDeclaration.EvidenceCode.LEASE_ENFORCED,
                        GovernanceDeclaration.EvidenceCode.CANCEL_CONFIRMED))),
                null);
    }

    private static Map<ExecutorDescriptor.Operation, OperationSemantics> defaultSemantics() {
        Map<ExecutorDescriptor.Operation, OperationSemantics> result =
                new EnumMap<>(ExecutorDescriptor.Operation.class);
        for (ExecutorDescriptor.Operation operation : ExecutorDescriptor.Operation.values()) {
            boolean cancellable = operation == ExecutorDescriptor.Operation.START
                    || operation == ExecutorDescriptor.Operation.EVENTS;
            result.put(operation, new OperationSemantics(
                    operation == ExecutorDescriptor.Operation.EVENTS ? 10_000 : 30_000,
                    operation == ExecutorDescriptor.Operation.START ? OperationSemantics.RetryMode.SAFE_ONLY
                            : OperationSemantics.RetryMode.NEVER,
                    1, 0, operation != ExecutorDescriptor.Operation.START, cancellable,
                    operation == ExecutorDescriptor.Operation.EVENTS ? 64 : null));
        }
        return result;
    }

    @Override
    public ExecutorDescriptor describe() {
        return descriptor;
    }

    @Override
    public synchronized RunnerHealth health(Instant observedAt) {
        Objects.requireNonNull(observedAt, "health observation time must not be null");
        long active = runs.values().stream().filter(run -> run.state == RunState.RUNNING).count();
        double load = Math.min(1.0, (double) active / descriptor.limits().maxConcurrentRuns());
        return new RunnerHealth(descriptor.executorId(), HealthState.AVAILABLE, load, observedAt,
                traceId("health", descriptor.executorId()), "reference executor ready");
    }

    @Override
    public synchronized StartResult start(RunnerContext context) {
        Objects.requireNonNull(context, "runner context must not be null");
        if (!descriptor.executorId().equals(context.executorId())) {
            return rejectedStart(context, "EXECUTOR_SCOPE_MISMATCH", "executor identity does not match descriptor");
        }
        if (!context.executableAtRequestedTime()) {
            return rejectedStart(context, "LEASE_OR_ASSIGNMENT_INVALID", "lease or assignment is not valid");
        }
        RunKey key = new RunKey(context.organizationId(), context.runId());
        StartedRun existing = runs.get(key);
        if (existing != null) {
            if (existing.context.semanticFingerprint().equals(context.semanticFingerprint())) {
                return existing.startResult;
            }
            return rejectedStart(context, "IDEMPOTENCY_CONFLICT", "run already has a different start request");
        }
        StartedRun run = new StartedRun(context);
        run.state = RunState.RUNNING;
        run.startResult = new StartResult(context.requestId(), context.idempotencyKey(), context.runId(),
                OperationStatus.ACCEPTED, RunState.RUNNING, context.traceId(), null);
        run.result = runningResult(run, "started");
        runs.put(key, run);
        emit(run, AgentEvent.EventKind.STARTED, RunState.RUNNING, "started", null, null, null);
        return run.startResult;
    }

    private StartResult rejectedStart(RunnerContext context, String code, String message) {
        return new StartResult(context.requestId(), context.idempotencyKey(), context.runId(),
                OperationStatus.REJECTED, RunState.REJECTED, context.traceId(),
                error(code, message, context.traceId()));
    }

    /** Executes the reference text operation synchronously; it only creates an in-memory result reference. */
    public synchronized AgentResult execute(StableId organizationId, StableId runId) {
        StartedRun run = runs.get(new RunKey(organizationId, runId));
        if (run == null) {
            StableId trace = traceId("execute", runId);
            return AgentResult.rejected(organizationId, descriptor.executorId(), runId, trace,
                    error("RUN_NOT_FOUND", "run was not found", trace));
        }
        if (run.state.terminal()) return run.result;
        if (run.state != RunState.RUNNING) return run.result;
        String text = run.context.inputs().getOrDefault("text", "").strip();
        emit(run, AgentEvent.EventKind.PROGRESS, RunState.RUNNING, "processing structured text", null, null, null);
        StableId artifactId = new StableId("artifact-" + suffix(run.context.runId() + "|" + text));
        StableId evidenceId = new StableId("evidence-" + suffix(run.context.runId() + "|" + text));
        String digest = sha256("reference-text|" + text);
        ArtifactRef artifact = new ArtifactRef(artifactId, "text/plain",
                "memory://reference/" + artifactId.value(), digest, text.length());
        EvidenceRef evidence = new EvidenceRef(evidenceId, "reference.result", sha256("evidence|" + digest));
        run.state = RunState.SUCCEEDED;
        run.result = new AgentResult(run.context.organizationId(), descriptor.executorId(), run.context.runId(),
                RunState.SUCCEEDED, "processed structured text", List.of(artifact), List.of(evidence),
                Usage.empty(), new BudgetReport(0, run.context.budget().maxActions()), run.context.traceId(), null);
        emit(run, AgentEvent.EventKind.RESULT, RunState.SUCCEEDED, "completed", null, artifactId, null);
        return run.result;
    }

    @Override
    public synchronized EventPage events(StableId requestId, StableId organizationId, StableId executorId,
                                          StableId runId, EventCursor cursor) {
        Objects.requireNonNull(requestId, "event request id must not be null");
        Objects.requireNonNull(organizationId, "event organization id must not be null");
        Objects.requireNonNull(executorId, "event executor id must not be null");
        Objects.requireNonNull(runId, "event run id must not be null");
        Objects.requireNonNull(cursor, "event cursor must not be null");
        StableId trace = traceId("events", runId);
        StartedRun run = runs.get(new RunKey(organizationId, runId));
        if (run == null) return new EventPage(requestId, executorId, organizationId, runId, List.of(), cursor, trace,
                error("RUN_NOT_FOUND", "run was not found", trace));
        if (!descriptor.executorId().equals(executorId)) {
            return new EventPage(requestId, executorId, organizationId, runId, List.of(), cursor, trace,
                    error("EXECUTOR_SCOPE_MISMATCH", "executor identity does not match descriptor", trace));
        }
        List<AgentEvent> page = run.events.stream().filter(event -> event.sequence() > cursor.sequence()).toList();
        long nextSequence = page.isEmpty() ? cursor.sequence() : page.get(page.size() - 1).sequence();
        return new EventPage(requestId, executorId, organizationId, runId, page,
                new EventCursor(nextSequence, runId + ":" + nextSequence), trace, null);
    }

    @Override
    public synchronized Cancellation.Ack cancel(Cancellation request) {
        Objects.requireNonNull(request, "cancellation must not be null");
        CancelKey cancelKey = new CancelKey(request.organizationId(), request.runId(), request.idempotencyKey());
        Cancellation.Ack previous = cancelAcks.get(cancelKey);
        if (previous != null) return previous;
        StartedRun run = runs.get(new RunKey(request.organizationId(), request.runId()));
        if (run == null || !descriptor.executorId().equals(request.executorId())) {
            Cancellation.Ack ack = ack(request, OperationStatus.NOT_FOUND, false,
                    error("RUN_NOT_FOUND", "run was not found in this executor", request.traceId()));
            cancelAcks.put(cancelKey, ack);
            return ack;
        }
        if (run.state.terminal()) {
            Cancellation.Ack ack = ack(request, OperationStatus.ALREADY_DONE, false, null);
            cancelAcks.put(cancelKey, ack);
            return ack;
        }
        emit(run, AgentEvent.EventKind.CANCEL_REQUESTED, RunState.CANCELLING, request.reason(), null, null, null);
        run.state = RunState.CANCELLING;
        emit(run, AgentEvent.EventKind.CANCEL_CONFIRMED, RunState.CANCELLED, "cancelled", null, null, null);
        run.state = RunState.CANCELLED;
        run.result = new AgentResult(run.context.organizationId(), descriptor.executorId(), run.context.runId(),
                RunState.CANCELLED, "cancelled", List.of(), List.of(), Usage.empty(),
                new BudgetReport(0, run.context.budget().maxActions()), request.traceId(), null);
        Cancellation.Ack ack = ack(request, OperationStatus.CONFIRMED, true, null);
        cancelAcks.put(cancelKey, ack);
        return ack;
    }

    private Cancellation.Ack ack(Cancellation request, OperationStatus status, boolean confirmed,
                                 StructuredError error) {
        return new Cancellation.Ack(request.requestId(), request.idempotencyKey(), request.runId(), status,
                confirmed, request.traceId(), error);
    }

    @Override
    public synchronized AgentResult result(StableId organizationId, StableId executorId, StableId runId) {
        StableId trace = traceId("result", runId);
        StartedRun run = runs.get(new RunKey(organizationId, runId));
        if (run == null) {
            return AgentResult.rejected(organizationId, executorId, runId, trace,
                    error("RUN_NOT_FOUND", "run was not found", trace));
        }
        if (!descriptor.executorId().equals(executorId)) {
            return AgentResult.rejected(organizationId, executorId, runId, trace,
                    error("EXECUTOR_SCOPE_MISMATCH", "executor identity does not match descriptor", trace));
        }
        return run.result;
    }

    /** Explicitly delegates an action request to the host-provided client and never executes it locally. */
    public synchronized ActionResult requestAction(ActionRequest action, RunnerContext context) {
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(context, "action context must not be null");
        StableId trace = context.traceId();
        StartedRun run = runs.get(new RunKey(context.organizationId(), context.runId()));
        if (run == null || !descriptor.executorId().equals(context.executorId())) {
            return ActionResult.rejected(action.actionId(), error("RUN_NOT_FOUND", "run was not found", trace));
        }
        if (actionClient == null) {
            return ActionResult.rejected(action.actionId(),
                    error("ACTION_CLIENT_NOT_CONFIGURED", "host action client is not configured", trace));
        }
        ActionResult result = actionClient.request(action, context);
        return result == null
                ? ActionResult.rejected(action.actionId(), error("ACTION_CLIENT_INVALID_RESULT",
                "host action client returned no result", trace))
                : result;
    }

    private void emit(StartedRun run, AgentEvent.EventKind kind, RunState state, String message,
                      ActionRequest actionRequest, StableId resultRef, StructuredError error) {
        long sequence = run.events.size() + 1L;
        RunnerContext context = run.context;
        run.events.add(new AgentEvent(
                SchemaVersion.V1_0,
                new StableId("event-" + suffix(context.runId() + "|" + sequence)),
                sequence,
                Instant.now(),
                context.traceId(),
                context.organizationId(),
                context.executorId(),
                context.agentProfileId(),
                context.agentInstance().agentInstanceId(),
                context.resourceScope().resourceSpaceId(),
                null,
                context.runId(),
                context.nodeId(),
                null,
                null,
                null,
                null,
                state,
                kind,
                message,
                actionRequest,
                resultRef,
                error));
    }

    private static AgentResult runningResult(StartedRun run, String summary) {
        return new AgentResult(run.context.organizationId(), run.context.executorId(), run.context.runId(),
                RunState.RUNNING, summary, List.of(), List.of(), Usage.empty(),
                new BudgetReport(0, run.context.budget().maxActions()), run.context.traceId(), null);
    }

    private static StructuredError error(String code, String message, StableId traceId) {
        return new StructuredError(code, message, false, Map.of(), traceId);
    }

    private static StableId traceId(String operation, StableId value) {
        return new StableId("trace-" + suffix(operation + "|" + value.value()));
    }

    private static String suffix(String value) {
        return sha256(value).substring("sha256:".length(), "sha256:".length() + 24);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("sha256:");
            for (byte item : bytes) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required by the SDK", error);
        }
    }

    private record RunKey(StableId organizationId, StableId runId) {
    }

    private record CancelKey(StableId organizationId, StableId runId, StableId idempotencyKey) {
    }

    private static final class StartedRun {
        private final RunnerContext context;
        private final List<AgentEvent> events = new ArrayList<>();
        private RunState state;
        private StartResult startResult;
        private AgentResult result;

        private StartedRun(RunnerContext context) {
            this.context = context;
        }
    }

    private static final class CapabilityDescriptorFactory {
        private final com.ouisani.aios.sdk.v1.CapabilityDescriptor value =
                new com.ouisani.aios.sdk.v1.CapabilityDescriptor(
                        new StableId("text.process"), SchemaVersion.V1_0, Set.of("normalize"),
                        new StableId("schema.text.input"), new StableId("schema.text.output"));

        private com.ouisani.aios.sdk.v1.CapabilityDescriptor value() {
            return value;
        }
    }
}
