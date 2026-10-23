package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.ExecutorStatus;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.tool.QueryEngine;
import com.ouisani.aios.core.tool.QueryEngineEventListener;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolSdk;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Preview AgentAdapter backed by the existing QueryEngine.
 *
 * <p>The adapter owns the Run identity and freezes the ToolSet at start.  The
 * QueryEngine receives {@code includeGlobalTools=false}, an injected governed
 * executor and a stable Run-id supplier; it does not know this adapter,
 * the control-plane registry, HTTP or the UI.</p>
 */
public final class BuiltinQueryAgentAdapter implements AgentAdapter, AutoCloseable {

    public static final String ADAPTER_TYPE = "builtin-query";
    private static final int DEFAULT_MAX_CONCURRENT_RUNS = 4;
    private static final int DEFAULT_MAX_EVENT_BATCH = 256;
    private static final long DEFAULT_MAX_BUDGET_MILLIS = 3_600_000L;

    private final StableId executorId;
    private final List<Tool<? extends ToolInput>> fixedToolSet;
    private final List<CapabilityDescriptor> capabilities;
    private final Map<String, CapabilityDescriptor> capabilityByTool;
    private final GovernedToolExecutor governedToolExecutor;
    private final GovernanceLevel governanceLevel;
    private final AdapterLimits limits;
    private final QueryEngineFactory engineFactory;
    private final ResourceDirectoryResolver resourceDirectoryResolver;
    private final ExecutorService workers;
    private final boolean shutdownWorkers;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong eventCursorSequence = new AtomicLong();
    private final ConcurrentHashMap<StableId, RunContext> runs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<StableId, StableId> startKeys = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<AdapterEvent> eventStream = new CopyOnWriteArrayList<>();

    /**
     * Production convenience constructor.  The resolver is deliberately
     * explicit: a logical ResourceSpace id is not silently treated as a
     * filesystem path.
     */
    public BuiltinQueryAgentAdapter(StableId executorId,
                                   ToolSdk sdk,
                                   List<Tool<? extends ToolInput>> fixedToolSet,
                                   List<CapabilityDescriptor> capabilities,
                                   GovernedToolExecutor governedToolExecutor,
                                   GovernanceLevel governanceLevel,
                                   ResourceDirectoryResolver resourceDirectoryResolver) {
        this(executorId, defaultFactory(sdk), fixedToolSet, capabilities,
                governedToolExecutor, governanceLevel, true, resourceDirectoryResolver,
                DEFAULT_MAX_CONCURRENT_RUNS, DEFAULT_MAX_EVENT_BATCH,
                DEFAULT_MAX_BUDGET_MILLIS, Executors.newVirtualThreadPerTaskExecutor(), true);
    }

    /**
     * Test/composition constructor.  The engine factory is the only seam for
     * a Fake LLM; production callers use the constructor above.
     */
    public BuiltinQueryAgentAdapter(StableId executorId,
                                   QueryEngineFactory engineFactory,
                                   List<Tool<? extends ToolInput>> fixedToolSet,
                                   List<CapabilityDescriptor> capabilities,
                                   GovernedToolExecutor governedToolExecutor,
                                   GovernanceLevel governanceLevel,
                                   boolean allToolCallsGoverned,
                                   ResourceDirectoryResolver resourceDirectoryResolver,
                                   int maxConcurrentRuns,
                                   int maxEventBatch,
                                   long maxBudgetMillis,
                                   ExecutorService workers,
                                   boolean shutdownWorkers) {
        this.executorId = Objects.requireNonNull(executorId, "executor id must not be null");
        this.engineFactory = Objects.requireNonNull(engineFactory, "engine factory must not be null");
        this.fixedToolSet = immutableTools(fixedToolSet);
        this.capabilities = immutableCapabilities(capabilities);
        this.capabilityByTool = indexCapabilities(this.fixedToolSet, this.capabilities);
        this.governedToolExecutor = Objects.requireNonNull(
                governedToolExecutor, "governed tool executor must not be null");
        this.governanceLevel = validateGovernance(governanceLevel, allToolCallsGoverned);
        this.resourceDirectoryResolver = Objects.requireNonNull(
                resourceDirectoryResolver, "resource directory resolver must not be null");
        if (maxConcurrentRuns < 1 || maxEventBatch < 1 || maxBudgetMillis < 1) {
            throw new IllegalArgumentException("adapter limits must be positive");
        }
        this.limits = new AdapterLimits(maxConcurrentRuns, maxEventBatch, maxBudgetMillis);
        this.workers = Objects.requireNonNull(workers, "worker executor must not be null");
        this.shutdownWorkers = shutdownWorkers;
    }

    @Override
    public AdapterDescription describe() {
        return new AdapterDescription(executorId, ADAPTER_TYPE, PREVIEW_VERSION,
                capabilities, Set.of(CapabilityFlag.EVENTS, CapabilityFlag.CANCEL),
                limits, governanceLevel);
    }

    @Override
    public AdapterHealth health(Instant observedAt) {
        Objects.requireNonNull(observedAt, "health observedAt must not be null");
        if (closed.get()) return new AdapterHealth(HealthState.OFFLINE, 0, observedAt, "closed");
        long active = runs.values().stream()
                .filter(context -> !context.state().terminal())
                .count();
        double load = Math.min(1d, ((double) active) / limits.maxConcurrentRuns());
        HealthState state = active >= limits.maxConcurrentRuns()
                ? HealthState.DEGRADED : HealthState.AVAILABLE;
        return new AdapterHealth(state, load, observedAt, "activeRuns=" + active);
    }

    @Override
    public synchronized StartResult start(StartRequest request) {
        Objects.requireNonNull(request, "start request must not be null");
        if (closed.get()) return rejectedStart(request.runId(), "adapter_closed", false);
        StartResult validation = validateStart(request);
        if (validation != null) return validation;

        StableId priorRun = startKeys.get(request.idempotencyKey());
        if (priorRun != null) {
            if (priorRun.equals(request.runId())) {
                RunContext existing = runs.get(priorRun);
                return new StartResult(OperationStatus.ALREADY_DONE, priorRun,
                        existing == null ? AdapterRunState.REJECTED : existing.state(), null);
            }
            return new StartResult(OperationStatus.CONFLICT, request.runId(),
                    AdapterRunState.REJECTED, error("start_idempotency_conflict",
                            "start idempotency key belongs to another run", false));
        }
        if (runs.containsKey(request.runId())) {
            return new StartResult(OperationStatus.CONFLICT, request.runId(),
                    AdapterRunState.REJECTED, error("run_already_started",
                            "run already has an adapter instance", false));
        }
        long active = runs.values().stream()
                .filter(context -> !context.state().terminal())
                .count();
        if (active >= limits.maxConcurrentRuns()) {
            return rejectedStart(request.runId(), "adapter_capacity_exceeded", true);
        }

        RunContext context = new RunContext(request);
        QueryEngineEventListener listener = event -> onQueryEvent(context, event);
        try {
            String workingDirectory = Objects.requireNonNull(
                    resourceDirectoryResolver.resolve(request.resourceScope()),
                    "resource directory resolver returned null");
            if (workingDirectory.isBlank()) {
                return rejectedStart(request.runId(), "resource_directory_missing", false);
            }
            context.engine = engineFactory.create(request, fixedToolSet, governedToolExecutor,
                    listener, workingDirectory);
            if (context.engine == null) return rejectedStart(request.runId(),
                    "query_engine_creation_failed", false);
        } catch (RuntimeException failure) {
            return rejectedStart(request.runId(), "query_engine_creation_failed", false);
        }

        startKeys.put(request.idempotencyKey(), request.runId());
        runs.put(request.runId(), context);
        append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED,
                AdapterRunState.STARTING, new EventPayload.Data("agent.started", Map.of(
                        "executorId", executorId.value(),
                        "agentInstanceId", request.agentInstance().agentInstanceId().value(),
                        "resourceSpaceId", request.resourceScope().resourceSpace().resourceSpaceId().value())),
                "started", null);
        try {
            context.future = workers.submit(() -> execute(context));
        } catch (RuntimeException failure) {
            runs.remove(request.runId(), context);
            startKeys.remove(request.idempotencyKey(), request.runId());
            context.state = AdapterRunState.REJECTED;
            return rejectedStart(request.runId(), "adapter_worker_rejected", true);
        }
        return new StartResult(OperationStatus.ACCEPTED, request.runId(),
                AdapterRunState.STARTING, null);
    }

    @Override
    public List<AdapterEvent> events(EventCursor cursor) {
        EventCursor effective = cursor == null ? EventCursor.initial() : cursor;
        return eventStream.stream()
                .filter(event -> event.cursor().sequence() > effective.sequence())
                .sorted(Comparator.comparingLong(event -> event.cursor().sequence()))
                .limit(limits.maxEventBatch())
                .toList();
    }

    @Override
    public List<AdapterEvent> events(StableId runId, EventCursor cursor) {
        Objects.requireNonNull(runId, "event run id must not be null");
        RunContext context = runs.get(runId);
        if (context == null) return List.of();
        EventCursor effective = cursor == null ? EventCursor.initial() : cursor;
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
        StableId prior = context.cancelKeys.putIfAbsent(request.idempotencyKey(), request.runId());
        if (prior != null) {
            return new CancelResult(OperationStatus.ALREADY_DONE, request.runId(),
                    context.state == AdapterRunState.CANCELLED, null);
        }
        if (context.state.terminal()) {
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error("run_terminal", "run is already terminal", false));
        }
        context.cancelRequested = true;
        context.state = AdapterRunState.CANCELLING;
        append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS, AdapterRunState.CANCELLING,
                new EventPayload.Data("agent.cancel_requested", Map.of(
                        "reasonCode", safeReasonCode(request.reason()))),
                "cancel requested", null);
        try {
            context.engine.requestInterrupt();
        } catch (RuntimeException failure) {
            return new CancelResult(OperationStatus.REJECTED, request.runId(), false,
                    error("cancel_propagation_failed", "query cancellation could not be requested", true));
        }
        // A cancellation acknowledgement is only confirmed after the worker
        // reaches a terminal safe point.  Keep the bounded wait here so a
        // stuck provider cannot turn the control-plane request into an
        // unbounded HTTP operation; the caller receives ACCEPTED when the
        // adapter still needs time to settle.
        Future<?> future = context.future;
        if (future != null) {
            try {
                future.get(2, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException timeout) {
                return new CancelResult(OperationStatus.ACCEPTED, request.runId(), false, null);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return new CancelResult(OperationStatus.ACCEPTED, request.runId(), false, null);
            } catch (java.util.concurrent.ExecutionException ignored) {
                // The worker records a structured terminal failure below.
            }
        }
        return new CancelResult(OperationStatus.CONFIRMED, request.runId(),
                context.state == AdapterRunState.CANCELLED, null);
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

    @Override
    public AdapterResult result(StableId runId) {
        Objects.requireNonNull(runId, "run id must not be null");
        RunContext context = runs.get(runId);
        if (context == null) {
            return new AdapterResult(runId, ResultStatus.REJECTED, "",
                    List.of(), List.of(), error("run_not_found",
                    "run is not known to this adapter", false));
        }
        AdapterResult result = context.result;
        if (result != null) return result;
        return new AdapterResult(runId, ResultStatus.RUNNING, "",
                List.of(), List.of(), null);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (RunContext context : runs.values()) {
            if (!context.state.terminal()) {
                context.cancelRequested = true;
                try {
                    context.engine.requestInterrupt();
                } catch (RuntimeException ignored) {
                    // Closing is best-effort; the result remains structured.
                }
            }
        }
        if (shutdownWorkers) workers.shutdownNow();
    }

    private void execute(RunContext context) {
        context.state = AdapterRunState.RUNNING;
        append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                AdapterRunState.RUNNING, new EventPayload.Data("agent.progress", Map.of(
                        "state", "RUNNING",
                        "runId", context.request.runId().value())),
                "running", null);
        long started = System.currentTimeMillis();
        String prompt = context.request.inputs().getOrDefault("prompt",
                context.request.inputs().getOrDefault("message", ""));
        try (com.ouisani.aios.core.llm.LlmCallContext.Scope ignored =
                     com.ouisani.aios.core.llm.LlmCallContext.open(
                             com.ouisani.aios.core.llm.ProviderCallContext.from(
                                     context.request, context.request.nodeId()))) {
            String response = context.engine.query(prompt);
            long duration = Math.max(0L, System.currentTimeMillis() - started);
            if (context.cancelRequested || context.engine.isInterruptRequested()) {
                finishCancelled(context);
            } else if (context.terminalFailure) {
                // The listener may have rejected an action/capability while
                // the QueryEngine was still unwinding.  Do not overwrite that
                // structured failure with a misleading success result.
            } else if (duration > limits.maxBudgetMillis()) {
                finishFailed(context, "budget_exceeded", "run exceeded its declared duration budget");
            } else {
                context.state = AdapterRunState.SUCCEEDED;
                context.result = new AdapterResult(context.request.runId(), ResultStatus.SUCCEEDED,
                        safeSummary(response), List.of(), List.of(), null, context.usage, null);
                append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT,
                        AdapterRunState.SUCCEEDED, new EventPayload.Data("agent.result", Map.of(
                                "status", "SUCCEEDED",
                                "summaryLength", Integer.toString(response == null ? 0 : response.length()))),
                        safeSummary(response), null);
            }
        } catch (RuntimeException failure) {
            if (context.cancelRequested || context.engine.isInterruptRequested()) {
                finishCancelled(context);
            } else {
                finishFailed(context, "query_failed", "QueryEngine execution failed");
            }
        }
    }

    private void finishCancelled(RunContext context) {
        context.state = AdapterRunState.CANCELLED;
        context.result = new AdapterResult(context.request.runId(), ResultStatus.CANCELLED,
                "", List.of(), List.of(), error("run_cancelled", "run was cancelled", false));
        append(context, ControlPlaneEvent.Type.RUN_CANCELLED, AdapterRunState.CANCELLED,
                new EventPayload.Data("agent.cancelled", Map.of("status", "CANCELLED")),
                "cancelled", null);
    }

    private void finishFailed(RunContext context, String code, String message) {
        context.terminalFailure = true;
        context.state = AdapterRunState.FAILED;
        context.result = new AdapterResult(context.request.runId(), ResultStatus.FAILED,
                "", List.of(), List.of(), error(code, message, false));
        append(context, ControlPlaneEvent.Type.ERROR, AdapterRunState.FAILED,
                new EventPayload.Error(code, message, false, Map.of()), message, null);
    }

    private void onQueryEvent(RunContext context, QueryEngineEventListener.QueryEngineEvent event) {
        if (event == null || !context.request.runId().value().equals(event.runId())) return;
        switch (event.kind()) {
            case STARTED -> append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                    context.state, new EventPayload.Data("agent.query_started", event.details()),
                    "query started", null);
            case PROGRESS -> append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                    context.state, new EventPayload.Data("agent.progress", event.details()),
                    "query progress", null);
            case ACTION_REQUESTED -> {
                CapabilityDescriptor capability = capabilityByTool.get(event.toolName());
                if (capability == null) {
                    finishFailed(context, "capability_manifest_mismatch",
                            "tool has no declared capability");
                    return;
                }
                if (event.actionDigest() == null || event.actionDigest().isBlank()) {
                    finishFailed(context, "action_digest_missing", "QueryEngine action digest is missing");
                    return;
                }
                String actionKey = event.actionDigest().replace(':', '-');
                StableId actionId = new StableId("action-" + actionKey);
                StableId idempotencyKey = new StableId("action-key-" + actionKey);
                ActionRequest action = new ActionRequest(actionId, idempotencyKey,
                        capability.capabilityId(), event.toolName(), event.actionDigest(),
                        Map.of("tool", event.toolName(),
                                "readOnly", event.details().getOrDefault("readOnly", "false")));
                append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                        context.state, new EventPayload.Data("agent.action_requested", Map.of(
                                "actionId", actionId.value(),
                                "capabilityId", capability.capabilityId().value(),
                                "operation", event.toolName(),
                                "actionDigest", event.actionDigest() == null ? "" : event.actionDigest())),
                        "action requested", action);
            }
            case RESULT -> append(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS,
                    context.state, new EventPayload.Data("agent.action_result", event.details()),
                    "action completed", null);
            case USAGE -> accumulateUsage(context, event.details());
            case ERROR -> finishFailed(context,
                    safeErrorCode(event.details().get("code")),
                    "QueryEngine reported an error");
            case CANCELLED -> context.cancelRequested = true;
        }
    }

    private static void accumulateUsage(RunContext context, Map<String, String> details) {
        try {
            long input = Long.parseLong(details.getOrDefault("inputTokens", "-1"));
            long output = Long.parseLong(details.getOrDefault("outputTokens", "-1"));
            if (input < 0 || output < 0) return;
            java.math.BigDecimal cost = details.containsKey("cost")
                    ? new java.math.BigDecimal(details.get("cost")) : null;
            String currency = details.get("currency");
            AgentAdapter.UsageReport prior = context.usage;
            if (prior == null) {
                context.usage = new AgentAdapter.UsageReport(input, output, cost, currency);
                return;
            }
            java.math.BigDecimal totalCost = prior.cost() == null || cost == null
                    ? null : prior.cost().add(cost);
            String totalCurrency = totalCost == null ? null : prior.currency();
            if (totalCost != null && !prior.currency().equals(currency)) {
                totalCost = null;
                totalCurrency = null;
            }
            context.usage = new AgentAdapter.UsageReport(
                    prior.inputTokens() + input, prior.outputTokens() + output,
                    totalCost, totalCurrency);
        } catch (RuntimeException ignored) {
            // Malformed provider usage is not converted into a fabricated fact.
        }
    }

    private StartResult validateStart(StartRequest request) {
        ExecutorAssignment assignment = request.assignment();
        AssignmentLease lease = request.lease();
        Instant at = request.requestedAt();
        if (!executorId.equals(assignment.executorId())
                || !executorId.equals(request.agentInstance().executorId())) {
            return rejectedStart(request.runId(), "executor_identity_mismatch", false);
        }
        if (!request.runId().equals(lease.runId())
                || !assignment.assignmentId().equals(lease.assignmentId())) {
            return rejectedStart(request.runId(), "assignment_lease_mismatch", false);
        }
        if (!request.runId().equals(request.agentInstance().runId())) {
            return rejectedStart(request.runId(), "agent_instance_run_mismatch", false);
        }
        if (!assignment.isValidAt(at)) {
            return rejectedStart(request.runId(), "assignment_expired", false);
        }
        if (!lease.isValidAt(at)) {
            return rejectedStart(request.runId(), "lease_expired", false);
        }
        if (!request.inputs().containsKey("prompt") && !request.inputs().containsKey("message")) {
            return rejectedStart(request.runId(), "prompt_missing", false);
        }
        return null;
    }

    private void append(RunContext context,
                        ControlPlaneEvent.Type type,
                        AdapterRunState state,
                        EventPayload payload,
                        String message,
                        ActionRequest actionRequest) {
        long sequence = context.eventSequence.incrementAndGet();
        EventEnvelope envelope = new EventEnvelope(PREVIEW_VERSION,
                new StableId("event-" + UUID.randomUUID()), type, sequence,
                Instant.now(), "adapter-" + executorId.value(), payload,
                context.request.assignment().organizationId(), executorId,
                context.request.assignment().agentProfileId(),
                context.request.agentInstance().agentInstanceId(),
                context.request.resourceScope().resourceSpace().resourceSpaceId(),
                null, context.request.runId(), null, null);
        AdapterEvent event = new AdapterEvent(
                new EventCursor(eventCursorSequence.incrementAndGet(), envelope.eventId().value()),
                envelope, state, message, actionRequest);
        context.events.add(event);
        eventStream.add(event);
    }

    private static OperationResult unsupported(StableId runId, String code) {
        return new OperationResult(OperationStatus.REJECTED, runId, null,
                error(code, "operation is not supported by BuiltinQueryAgentAdapter", false));
    }

    private static StartResult rejectedStart(StableId runId, String code, boolean retryable) {
        return new StartResult(OperationStatus.REJECTED, runId, AdapterRunState.REJECTED,
                error(code, code.replace('_', ' '), retryable));
    }

    private static StructuredError error(String code, String message, boolean retryable) {
        return new StructuredError(code, message, retryable, Map.of());
    }

    private static String safeReasonCode(String reason) {
        if (reason == null || reason.isBlank()) return "unspecified";
        String value = reason.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9._:-]", "_");
        return value.isBlank() ? "unspecified" : value.substring(0, Math.min(80, value.length()));
    }

    private static String safeErrorCode(String code) {
        if (code == null || code.isBlank()) return "query_failed";
        String value = code.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9._:-]", "_");
        return value.isBlank() ? "query_failed" : value.substring(0, Math.min(80, value.length()));
    }

    private static String safeSummary(String summary) {
        if (summary == null) return "";
        return summary.length() <= 2_000 ? summary : summary.substring(0, 2_000);
    }

    private static GovernanceLevel validateGovernance(GovernanceLevel value,
                                                      boolean allToolCallsGoverned) {
        GovernanceLevel level = Objects.requireNonNull(value, "governance level must not be null");
        if (level == GovernanceLevel.RECOVERABLE) {
            throw new IllegalArgumentException(
                    "BuiltinQueryAgentAdapter has no checkpoint/resume conformance");
        }
        if (level.atLeast(GovernanceLevel.GOVERNED) && !allToolCallsGoverned) {
            throw new IllegalArgumentException(
                    "GOVERNED requires every tool path to use GovernedToolExecutor");
        }
        return level;
    }

    private static List<Tool<? extends ToolInput>> immutableTools(
            List<Tool<? extends ToolInput>> values) {
        if (values == null) throw new NullPointerException("fixed tool set must not be null");
        List<Tool<? extends ToolInput>> copy = List.copyOf(values);
        copy.forEach(tool -> {
            Objects.requireNonNull(tool, "fixed tool must not be null");
            if (tool.name() == null || tool.name().isBlank()) {
                throw new IllegalArgumentException("fixed tool name must not be blank");
            }
        });
        return copy;
    }

    private static List<CapabilityDescriptor> immutableCapabilities(
            List<CapabilityDescriptor> values) {
        if (values == null) throw new NullPointerException("capabilities must not be null");
        List<CapabilityDescriptor> copy = List.copyOf(values);
        Set<StableId> ids = new HashSet<>();
        copy.forEach(capability -> {
            Objects.requireNonNull(capability, "capability must not be null");
            if (!ids.add(capability.capabilityId())) {
                throw new IllegalArgumentException("duplicate capability id");
            }
        });
        return copy;
    }

    private static Map<String, CapabilityDescriptor> indexCapabilities(
            List<Tool<? extends ToolInput>> tools,
            List<CapabilityDescriptor> capabilities) {
        Map<String, CapabilityDescriptor> result = new HashMap<>();
        for (Tool<? extends ToolInput> tool : tools) {
            CapabilityDescriptor match = capabilities.stream()
                    .filter(capability -> capability.name().equals(tool.name())
                            || capability.operations().contains(tool.name()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "missing capability manifest for tool: " + tool.name()));
            result.put(tool.name(), match);
        }
        return Map.copyOf(result);
    }

    private static QueryEngineFactory defaultFactory(ToolSdk sdk) {
        Objects.requireNonNull(sdk, "ToolSdk must not be null");
        return (request, tools, governed, listener, workingDirectory) ->
                new QueryEngine(sdk,
                        request.agentInstance().agentInstanceId().value(),
                        workingDirectory, tools, false, 12, governed, listener,
                        () -> request.runId().value());
    }

    private static final class RunContext {
        private final StartRequest request;
        private final AtomicLong eventSequence = new AtomicLong();
        private final CopyOnWriteArrayList<AdapterEvent> events = new CopyOnWriteArrayList<>();
        private final ConcurrentHashMap<StableId, StableId> cancelKeys = new ConcurrentHashMap<>();
        private volatile QueryEngine engine;
        private volatile Future<?> future;
        private volatile AdapterRunState state = AdapterRunState.STARTING;
        private volatile boolean cancelRequested;
        private volatile boolean terminalFailure;
        private volatile AdapterResult result;
        private volatile AgentAdapter.UsageReport usage;

        private RunContext(StartRequest request) {
            this.request = request;
        }

        private AdapterRunState state() {
            return state;
        }
    }

    @FunctionalInterface
    public interface ResourceDirectoryResolver {
        String resolve(ResourceScope resourceScope);
    }

    @FunctionalInterface
    public interface QueryEngineFactory {
        QueryEngine create(StartRequest request,
                           List<Tool<? extends ToolInput>> fixedToolSet,
                           GovernedToolExecutor governedToolExecutor,
                           QueryEngineEventListener eventListener,
                           String workingDirectory);
    }
}
