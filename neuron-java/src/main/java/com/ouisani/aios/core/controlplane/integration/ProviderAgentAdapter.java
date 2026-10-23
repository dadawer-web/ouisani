package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.operation.CanonicalGovernanceContext;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.llm.LlmCallContext;
import com.ouisani.aios.core.llm.LlmCallGate;
import com.ouisani.aios.core.llm.LlmProvider;
import com.ouisani.aios.core.llm.LlmUsage;
import com.ouisani.aios.core.llm.ProviderCallContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Control-plane adapter for one configured {@link LlmProvider}.
 *
 * <p>The provider call is deliberately deferred.  {@link #start(StartRequest)}
 * only validates the run-scoped assignment and exposes a structured
 * {@code provider.infer} ActionRequest.  The provider is called only from the
 * canonical-context overload of {@link #result(StableId,
 * CanonicalGovernanceContext)}, after {@code AdapterExecutionService} has
 * claimed the durable Action and consumed the matching ALLOW_ONCE approval.
 * A direct legacy result call therefore cannot trigger a model request.</p>
 *
 * <p>This adapter does not expose checkpoint/resume and reports no
 * Recoverable capability.  Provider-reported token usage is passed through;
 * absent pricing remains absent rather than being estimated.</p>
 */
public final class ProviderAgentAdapter implements AgentAdapter, AutoCloseable {

    public static final String ADAPTER_TYPE = "llm-provider";
    public static final String INFER_OPERATION = "provider.infer";

    private final StableId executorId;
    private final LlmProvider provider;
    private final CapabilityDescriptor capability;
    private final GovernanceLevel governanceLevel;
    private final AdapterLimits limits;
    private final Clock clock;
    private final ConcurrentHashMap<StableId, RunContext> runs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<StableId, StartRecord> starts = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<AdapterEvent> eventStream = new CopyOnWriteArrayList<>();
    private final AtomicLong cursor = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    public ProviderAgentAdapter(StableId executorId,
                                LlmProvider provider,
                                CapabilityDescriptor capability,
                                GovernanceLevel governanceLevel,
                                AdapterLimits limits,
                                Clock clock) {
        this.executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        this.provider = Objects.requireNonNull(provider, "LLM provider must not be null");
        this.capability = Objects.requireNonNull(capability, "provider capability must not be null");
        if (!capability.supportsOperation(INFER_OPERATION)) {
            throw new IllegalArgumentException("provider capability must support " + INFER_OPERATION);
        }
        this.governanceLevel = Objects.requireNonNull(governanceLevel,
                "governance level must not be null");
        if (governanceLevel == GovernanceLevel.RECOVERABLE) {
            throw new IllegalArgumentException(
                    "ProviderAgentAdapter has no checkpoint/resume conformance");
        }
        this.limits = Objects.requireNonNull(limits, "adapter limits must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public AdapterDescription describe() {
        return new AdapterDescription(executorId, ADAPTER_TYPE, PREVIEW_VERSION,
                List.of(capability), Set.of(CapabilityFlag.EVENTS, CapabilityFlag.CANCEL),
                limits, governanceLevel);
    }

    @Override
    public AdapterHealth health(Instant observedAt) {
        Objects.requireNonNull(observedAt, "health observedAt must not be null");
        if (closed.get()) return new AdapterHealth(HealthState.OFFLINE, 0d, observedAt, "closed");
        try {
            boolean available = provider.isAvailable();
            long active = runs.values().stream()
                    .filter(context -> !context.state.terminal()).count();
            double load = Math.min(1d, ((double) active) / limits.maxConcurrentRuns());
            HealthState state = !available ? HealthState.DEGRADED
                    : active >= limits.maxConcurrentRuns() ? HealthState.DEGRADED
                    : HealthState.AVAILABLE;
            return new AdapterHealth(state, load, observedAt,
                    available ? "provider_available" : "provider_unavailable");
        } catch (RuntimeException failure) {
            return new AdapterHealth(HealthState.DEGRADED, 0d, observedAt,
                    "provider_health_failed");
        }
    }

    @Override
    public synchronized StartResult start(StartRequest request) {
        Objects.requireNonNull(request, "start request must not be null");
        if (closed.get()) return rejectedStart(request.runId(), "adapter_closed", false);
        StartResult invalid = validateStart(request);
        if (invalid != null) return invalid;

        StartRecord previous = starts.get(request.idempotencyKey());
        if (previous != null) {
            if (previous.request().equals(request)) return previous.result();
            return new StartResult(OperationStatus.CONFLICT, request.runId(),
                    AdapterRunState.REJECTED,
                    error("start_idempotency_conflict",
                            "start idempotency key belongs to another request", false));
        }
        if (runs.containsKey(request.runId())) {
            return rejectedStart(request.runId(), "run_already_started", false);
        }
        long active = runs.values().stream()
                .filter(context -> !context.state.terminal()).count();
        if (active >= limits.maxConcurrentRuns()) {
            return rejectedStart(request.runId(), "adapter_capacity_exceeded", true);
        }

        ActionRequest action = actionFor(request);
        RunContext context = new RunContext(request, action);
        runs.put(request.runId(), context);
        append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED,
                AdapterRunState.STARTING,
                new EventPayload.Data("provider.agent.started", Map.of(
                        "executorId", executorId.value(),
                        "agentInstanceId", request.agentInstance().agentInstanceId().value(),
                        "resourceSpaceId", request.resourceScope().resourceSpace()
                                .resourceSpaceId().value())),
                "provider adapter started", null);
        context.state = AdapterRunState.RUNNING;
        append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                AdapterRunState.RUNNING,
                new EventPayload.Data("provider.action.requested", Map.of(
                        "operation", INFER_OPERATION,
                        "actionId", action.actionId().value(),
                        "actionDigest", action.actionDigest())),
                "provider action awaiting canonical approval", action);
        StartResult result = new StartResult(OperationStatus.ACCEPTED, request.runId(),
                AdapterRunState.RUNNING, null);
        starts.put(request.idempotencyKey(), new StartRecord(request, result));
        return result;
    }

    @Override
    public List<AdapterEvent> events(EventCursor eventCursor) {
        EventCursor effective = eventCursor == null ? EventCursor.initial() : eventCursor;
        return eventStream.stream()
                .filter(event -> event.cursor().sequence() > effective.sequence())
                .sorted(Comparator.comparingLong(event -> event.cursor().sequence()))
                .limit(limits.maxEventBatch())
                .toList();
    }

    @Override
    public List<AdapterEvent> events(StableId runId, EventCursor eventCursor) {
        Objects.requireNonNull(runId, "event run id must not be null");
        RunContext context = runs.get(runId);
        if (context == null) return List.of();
        EventCursor effective = eventCursor == null ? EventCursor.initial() : eventCursor;
        return context.events.stream()
                .filter(event -> event.cursor().sequence() > effective.sequence())
                .sorted(Comparator.comparingLong(event -> event.cursor().sequence()))
                .limit(limits.maxEventBatch())
                .toList();
    }

    @Override
    public synchronized CancelResult cancel(CancelRequest request) {
        Objects.requireNonNull(request, "cancel request must not be null");
        RunContext context = runs.get(request.runId());
        if (context == null) {
            return new CancelResult(OperationStatus.NOT_FOUND, request.runId(), false,
                    error("run_not_found", "run is not known to this adapter", false));
        }
        if (context.cancelKeys.contains(request.idempotencyKey())) {
            return new CancelResult(OperationStatus.ALREADY_DONE, request.runId(),
                    context.state == AdapterRunState.CANCELLED, null);
        }
        context.cancelKeys.add(request.idempotencyKey());
        if (context.state.terminal()) {
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error("run_terminal", "run is already terminal", false));
        }
        context.state = AdapterRunState.CANCELLED;
        context.result = new AdapterResult(request.runId(), ResultStatus.CANCELLED,
                "provider action cancelled before dispatch", List.of(), List.of(), null);
        append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT,
                AdapterRunState.CANCELLED,
                new EventPayload.Data("provider.result", Map.of("status", "CANCELLED")),
                "provider action cancelled", null);
        return new CancelResult(OperationStatus.CONFIRMED, request.runId(), true, null);
    }

    @Override
    public OperationResult checkpoint(CheckpointRequest request) {
        Objects.requireNonNull(request, "checkpoint request must not be null");
        return unsupported(request.runId(), "checkpoint_unsupported");
    }

    @Override
    public OperationResult resume(ResumeRequest request) {
        Objects.requireNonNull(request, "resume request must not be null");
        return unsupported(request.runId(), "resume_unsupported");
    }

    /** Legacy read path.  It cannot dispatch a provider request without context. */
    @Override
    public AdapterResult result(StableId runId) {
        return result(runId, null);
    }

    /**
     * Dispatches the provider only after the verified canonical context has
     * crossed the Application Service boundary.
     */
    @Override
    public AdapterResult result(StableId runId, CanonicalGovernanceContext governanceContext) {
        Objects.requireNonNull(runId, "result run id must not be null");
        RunContext context = runs.get(runId);
        if (context == null) {
            return rejectedResult(runId, "run_not_found", "run is not known to this adapter");
        }
        synchronized (context) {
            if (context.result != null) return context.result;
            if (context.state == AdapterRunState.CANCELLED) {
                context.result = new AdapterResult(runId, ResultStatus.CANCELLED,
                        "provider action cancelled before dispatch", List.of(), List.of(), null);
                return context.result;
            }
            if (governanceContext == null
                    || !context.action.actionId().equals(governanceContext.actionId())
                    || !context.action.actionDigest().equals(governanceContext.actionDigest())) {
                return rejectedResult(runId, "canonical_context_required",
                        "provider dispatch requires the matching canonical governance context");
            }

            context.state = AdapterRunState.RUNNING;
            try {
                ProviderCallContext providerContext = new ProviderCallContext(
                        context.request.assignment().organizationId(), context.request.runId(),
                        context.request.nodeId(), context.request.agentInstance().agentInstanceId(),
                        context.request.agentInstance().agentProfileId(), executorId, null,
                        context.request.resourceScope().resourceSpace().resourceSpaceId(),
                        governanceContext.actionId(), "llm.inference");
                String prompt = context.request.inputs().getOrDefault("prompt",
                        context.request.inputs().getOrDefault("message", ""));
                String systemPrompt = context.request.inputs().getOrDefault("systemPrompt",
                        "You are a bounded Neuron executor. Return a concise answer only.");
                String response;
                try (LlmCallContext.Scope ignored = LlmCallGate.withContext(providerContext)) {
                    response = provider.think(prompt, systemPrompt);
                }
                String summary = safeSummary(response);
                if (summary.isBlank()) {
                    return fail(context, "provider_empty_result", "provider returned an empty result");
                }
                AgentAdapter.UsageReport usage = provider.lastUsage()
                        .map(ProviderAgentAdapter::usage)
                        .orElse(null);
                context.state = AdapterRunState.SUCCEEDED;
                context.result = new AdapterResult(runId, ResultStatus.SUCCEEDED, summary,
                        List.of(), List.of(), null, usage, null);
                append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT,
                        AdapterRunState.SUCCEEDED,
                        new EventPayload.Data("provider.result", Map.of(
                                "status", "SUCCEEDED",
                                "summaryLength", Integer.toString(summary.length()),
                                "usageReported", Boolean.toString(usage != null))),
                        "provider result ready", null);
                return context.result;
            } catch (RuntimeException failure) {
                return fail(context, "provider_call_failed", "provider request failed");
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (RunContext context : runs.values()) {
            synchronized (context) {
                if (!context.state.terminal()) {
                    context.state = AdapterRunState.CANCELLED;
                    context.result = new AdapterResult(context.request.runId(),
                            ResultStatus.CANCELLED, "provider adapter closed", List.of(), List.of(), null);
                }
            }
        }
    }

    private ActionRequest actionFor(StartRequest request) {
        String prompt = request.inputs().getOrDefault("prompt",
                request.inputs().getOrDefault("message", ""));
        String digest = sha256(request.assignment().organizationId().value() + "|"
                + request.runId().value() + "|"
                + (request.nodeId() == null ? "" : request.nodeId().value()) + "|"
                + capability.capabilityId().value() + "|" + INFER_OPERATION + "|" + prompt);
        return new ActionRequest(new StableId("provider-action-" + request.runId().value()),
                new StableId("provider-action-key-" + request.runId().value()),
                capability.capabilityId(), INFER_OPERATION, digest,
                Map.of("readOnly", "false", "resourceTarget", "provider-output",
                        "inputKind", "text"));
    }

    private StartResult validateStart(StartRequest request) {
        ExecutorAssignment assignment = request.assignment();
        AssignmentLease lease = request.lease();
        AgentInstanceRef instance = request.agentInstance();
        Instant at = request.requestedAt();
        if (!executorId.equals(assignment.executorId())
                || !executorId.equals(instance.executorId())) {
            return rejectedStart(request.runId(), "executor_identity_mismatch", false);
        }
        if (!request.runId().equals(lease.runId())
                || !assignment.assignmentId().equals(lease.assignmentId())) {
            return rejectedStart(request.runId(), "assignment_lease_mismatch", false);
        }
        if (!request.runId().equals(instance.runId())) {
            return rejectedStart(request.runId(), "agent_instance_run_mismatch", false);
        }
        if (!assignment.isValidAt(at)) {
            return rejectedStart(request.runId(), "assignment_expired", false);
        }
        if (!lease.isValidAt(at)) {
            return rejectedStart(request.runId(), "lease_expired", false);
        }
        if (!request.resourceScope().permissions().contains(INFER_OPERATION)) {
            return rejectedStart(request.runId(), "provider_permission_missing", false);
        }
        if (!request.inputs().containsKey("prompt") && !request.inputs().containsKey("message")) {
            return rejectedStart(request.runId(), "prompt_missing", false);
        }
        return null;
    }

    private void append(RunContext context, ControlPlaneEvent.Type type,
                        AdapterRunState state, EventPayload payload, String message,
                        ActionRequest action) {
        long sequence = context.sequence.incrementAndGet();
        StableId eventId = new StableId("event-" + executorId.value() + "-"
                + context.request.runId().value() + "-" + sequence);
        EventEnvelope envelope = new EventEnvelope(PREVIEW_VERSION, eventId, type, sequence,
                clock.instant(), "provider-adapter-" + executorId.value(), payload,
                context.request.assignment().organizationId(), executorId,
                context.request.assignment().agentProfileId(),
                context.request.agentInstance().agentInstanceId(),
                context.request.resourceScope().resourceSpace().resourceSpaceId(), null,
                context.request.runId(), context.request.nodeId(),
                context.request.resourceScope().policySet().policySetId());
        AdapterEvent event = new AdapterEvent(
                new EventCursor(cursor.incrementAndGet(), eventId.value()), envelope,
                state, message, action);
        context.events.add(event);
        eventStream.add(event);
    }

    private AdapterResult fail(RunContext context, String code, String message) {
        context.state = AdapterRunState.FAILED;
        context.result = new AdapterResult(context.request.runId(), ResultStatus.FAILED,
                message, List.of(), List.of(), error(code, message, true));
        append(context, ControlPlaneEvent.Type.ERROR, AdapterRunState.FAILED,
                new EventPayload.Error(code, message, true, Map.of()), message, null);
        return context.result;
    }

    private static AgentAdapter.UsageReport usage(LlmUsage value) {
        return new AgentAdapter.UsageReport(value.inputTokens(), value.outputTokens(),
                value.cost(), value.currency());
    }

    private static AdapterResult rejectedResult(StableId runId, String code, String message) {
        return new AdapterResult(runId, ResultStatus.REJECTED, "", List.of(), List.of(),
                error(code, message, false));
    }

    private static OperationResult unsupported(StableId runId, String code) {
        return new OperationResult(OperationStatus.REJECTED, runId, null,
                error(code, "operation is not supported by ProviderAgentAdapter", false));
    }

    private static StartResult rejectedStart(StableId runId, String code, boolean retryable) {
        return new StartResult(OperationStatus.REJECTED, runId, AdapterRunState.REJECTED,
                error(code, code.replace('_', ' '), retryable));
    }

    private static StructuredError error(String code, String message, boolean retryable) {
        return new StructuredError(code, message, retryable, Map.of());
    }

    private static String safeSummary(String value) {
        if (value == null) return "";
        String normalized = value.replace('\u0000', ' ').trim();
        return normalized.length() <= 2_000 ? normalized : normalized.substring(0, 2_000);
    }

    private static String sha256(String value) {
        try {
            return "sha256:" + java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private record StartRecord(StartRequest request, StartResult result) {
    }

    private static final class RunContext {
        private final StartRequest request;
        private final ActionRequest action;
        private final AtomicLong sequence = new AtomicLong();
        private final CopyOnWriteArrayList<AdapterEvent> events = new CopyOnWriteArrayList<>();
        private final Set<StableId> cancelKeys = ConcurrentHashMap.newKeySet();
        private AdapterRunState state = AdapterRunState.STARTING;
        private AdapterResult result;

        private RunContext(StartRequest request, ActionRequest action) {
            this.request = request;
            this.action = action;
        }
    }

}
