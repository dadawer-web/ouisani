package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.DomainEventPublisher;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Local Alpha Run control boundary.
 *
 * <p>This service owns only control facts.  It does not start a WorkflowEngine
 * thread, resolve a global Agent, or treat a ThreadLocal as Run state.  Every
 * lease and every callback is delegated to {@link ExecutorRouter}; a control
 * decision is recorded in the injected journal before it is published to the
 * transport adapter.</p>
 */
public final class RunApplicationService {

    @FunctionalInterface
    public interface AdapterResolver {
        Optional<AgentAdapter> resolve(StableId executorId);
    }

    public enum RunControlStatus {
        RUNNING,
        PAUSING,
        PAUSED,
        INTERRUPTED,
        CANCELLING,
        CANCELLED,
        SUCCEEDED,
        FAILED,
        IN_DOUBT;

        public boolean terminal() {
            return this == CANCELLED || this == SUCCEEDED || this == FAILED
                    || this == IN_DOUBT;
        }

        public boolean acceptsNewLease() {
            return this == RUNNING;
        }
    }

    public enum NodeExecutionStatus {
        NOT_STARTED,
        RUNNING,
        SUCCEEDED,
        FAILED_SAFE_TO_RETRY,
        FAILED,
        IN_DOUBT,
        CANCELLED;

        public boolean terminal() {
            return this == SUCCEEDED || this == FAILED || this == IN_DOUBT
                    || this == CANCELLED;
        }
    }

    public enum NodeOutcome {
        SUCCEEDED,
        FAILED_SAFE_TO_RETRY,
        FAILED,
        IN_DOUBT,
        CANCELLED
    }

    public enum Outcome {
        ACCEPTED,
        IDEMPOTENT,
        REJECTED,
        NOT_FOUND,
        CONFLICT
    }

    private record RunKey(StableId organizationId, StableId runId) {
        private RunKey {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
        }
    }

    private record NodeKey(StableId organizationId, StableId runId, StableId nodeId) {
        private NodeKey {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
        }
    }

    private record CommandKey(RunKey run, StableId idempotencyKey) {}

    private static final class RunContext {
        private final RunRegistration registration;
        private RunControlStatus status = RunControlStatus.RUNNING;
        private final Map<StableId, NodeContext> nodes = new HashMap<>();

        private RunContext(RunRegistration registration, RunControlStatus status) {
            this.registration = registration;
            this.status = Objects.requireNonNull(status, "run control status must not be null");
        }
    }

    private static final class NodeContext {
        private ExecutorRouter.RouteDecision route;
        private NodeExecutionStatus status = NodeExecutionStatus.NOT_STARTED;
        private String actionDigest;
        private StableId safeRetryEvidenceId;

        private NodeContext(ExecutorRouter.RouteDecision route) {
            this.route = route;
        }
    }

    private final ExecutorRouter router;
    private final AdapterResolver adapters;
    private final RunControlJournal journal;
    private final DomainEventPublisher publisher;
    private final Clock clock;
    private final Object lock = new Object();
    private final Map<RunKey, RunContext> runs = new HashMap<>();
    private final Map<CommandKey, CommandFingerprint> commands = new HashMap<>();
    private final Map<CommandKey, CommandResult> commandResults = new HashMap<>();

    public RunApplicationService(ExecutorRouter router,
                                 AdapterResolver adapters,
                                 RunControlJournal journal,
                                 DomainEventPublisher publisher,
                                 Clock clock) {
        this.router = Objects.requireNonNull(router, "executor router must not be null");
        this.adapters = Objects.requireNonNull(adapters, "adapter resolver must not be null");
        this.journal = Objects.requireNonNull(journal, "run control journal must not be null");
        this.publisher = Objects.requireNonNull(publisher, "event publisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** Registers an already-created canonical Run without starting execution. */
    public CommandResult registerRun(RunRegistration registration) {
        Objects.requireNonNull(registration, "run registration must not be null");
        synchronized (lock) {
            RunKey key = new RunKey(registration.organizationId(), registration.runId());
            RunContext existing = runs.get(key);
            if (existing != null) {
                if (existing.registration.equals(registration)) {
                    return new CommandResult(Outcome.IDEMPOTENT,
                            snapshot(existing), "run_already_registered", null);
                }
                return rejected(null, "RUN_SCOPE_CONFLICT", "run is bound to another scope");
            }
            String durableStatus = journal.currentStatus(
                    registration.organizationId(), registration.runId()).orElse(null);
            RunControlStatus recoveredStatus = "SUBMITTED".equals(durableStatus)
                    ? RunControlStatus.RUNNING
                    : durableStatus == null ? RunControlStatus.RUNNING
                    : parseRecoveredStatus(durableStatus);
            RunContext context = new RunContext(registration, recoveredStatus);
            if (recoveredStatus != RunControlStatus.RUNNING) {
                runs.put(key, context);
                return new CommandResult(Outcome.ACCEPTED, snapshot(context),
                        "run_recovered_without_resume", null);
            }
            if (!record(context, ControlPlaneEvent.Type.RUN_PROGRESS, null,
                    "run.registered", Map.of("phase", "RUNNING"),
                    "run registered")) {
                return rejected(null, "JOURNAL_WRITE_REJECTED", "run registration was not recorded");
            }
            runs.put(key, context);
            return new CommandResult(Outcome.ACCEPTED, snapshot(context),
                    "run_registered", null);
        }
    }

    /** Routes one canonical node; paused/interrupted runs cannot acquire a lease. */
    public RouteControlResult route(ExecutorRouter.RouteRequest request) {
        Objects.requireNonNull(request, "route request must not be null");
        synchronized (lock) {
            RunContext context = find(request.organizationId(), request.runId());
            if (context == null) return routeRejected("RUN_NOT_FOUND", "run is not registered");
            if (!context.status.acceptsNewLease()) {
                return routeRejected("RUN_NOT_ACCEPTING_LEASE", "run is not accepting new leases");
            }
            NodeContext old = context.nodes.get(request.nodeId());
            if (old != null && old.route != null
                    && old.route.assignmentLease().isValidAt(request.requestedAt())) {
                return new RouteControlResult(Outcome.CONFLICT, old.route,
                        snapshot(context), "NODE_LEASE_ALREADY_ACTIVE", null);
            }
            ExecutorRouter.RouteResult routed = router.routeForRunControl(request);
            if (!routed.outcome().equals(ExecutorRouter.Outcome.ROUTED)
                    && !routed.outcome().equals(ExecutorRouter.Outcome.IDEMPOTENT)) {
                return routeRejected(routed.error() == null ? "ROUTE_REJECTED" : routed.error().code(),
                        routed.error() == null ? "executor route was rejected" : routed.error().message());
            }
            NodeContext node = new NodeContext(routed.decision());
            context.nodes.put(request.nodeId(), node);
            if (!record(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS, node,
                    "run.node.routed", Map.of("state", "NOT_STARTED"),
                    "node lease issued")) {
                context.nodes.remove(request.nodeId());
                return routeRejected("JOURNAL_WRITE_REJECTED", "route decision was not recorded");
            }
            Outcome outcome = routed.outcome() == ExecutorRouter.Outcome.IDEMPOTENT
                    ? Outcome.IDEMPOTENT : Outcome.ACCEPTED;
            return new RouteControlResult(outcome, routed.decision(), snapshot(context),
                    null, null);
        }
    }

    /** Marks the point at which the adapter accepted a node for execution. */
    public CommandResult markStarted(NodeIdentity identity) {
        Objects.requireNonNull(identity, "node identity must not be null");
        synchronized (lock) {
            RunContext context = find(identity.organizationId(), identity.runId());
            NodeContext node = context == null ? null : context.nodes.get(identity.nodeId());
            if (context == null || node == null) return rejected(context,
                    "NODE_NOT_FOUND", "run node is not registered");
            if (!matches(node, identity)) return rejected(context,
                    "STALE_ASSIGNMENT", "node lease is no longer current");
            if (node.status == NodeExecutionStatus.IN_DOUBT) return rejected(context,
                    "IN_DOUBT_NOT_RESTARTABLE", "in-doubt side effects cannot be restarted");
            if (node.status != NodeExecutionStatus.NOT_STARTED) {
                return new CommandResult(Outcome.IDEMPOTENT, snapshot(context),
                        "node_already_started", null);
            }
            node.status = NodeExecutionStatus.RUNNING;
            if (!record(context, ControlPlaneEvent.Type.AGENT_INSTANCE_STARTED, node,
                    "run.node.started", Map.of("state", "RUNNING"), "node started")) {
                node.status = NodeExecutionStatus.NOT_STARTED;
                return rejected(context, "JOURNAL_WRITE_REJECTED", "node start was not recorded");
            }
            return new CommandResult(Outcome.ACCEPTED, snapshot(context), "node_started", null);
        }
    }

    /** Binds an action digest to the current assignment before approval is consumed. */
    public CommandResult bindAction(ActionBinding binding) {
        Objects.requireNonNull(binding, "action binding must not be null");
        synchronized (lock) {
            RunContext context = find(binding.organizationId(), binding.runId());
            NodeContext node = context == null ? null : context.nodes.get(binding.nodeId());
            if (context == null || node == null) return rejected(context,
                    "NODE_NOT_FOUND", "run node is not registered");
            if (!matches(node, binding.identity())) return rejected(context,
                    "STALE_ASSIGNMENT", "action belongs to an old assignment");
            node.actionDigest = binding.actionDigest();
            if (!record(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS, node,
                    "run.action.bound", Map.of("state", "ACTION_BOUND"),
                    "action request bound to current assignment")) {
                return rejected(context, "JOURNAL_WRITE_REJECTED", "action binding was not recorded");
            }
            return new CommandResult(Outcome.ACCEPTED, snapshot(context),
                    "action_bound", null);
        }
    }

    /** Records a structured node result and refuses unsafe replay. */
    public CommandResult recordOutcome(NodeOutcomeCommand command) {
        Objects.requireNonNull(command, "node outcome command must not be null");
        synchronized (lock) {
            RunContext context = find(command.organizationId(), command.runId());
            NodeContext node = context == null ? null : context.nodes.get(command.nodeId());
            if (context == null || node == null) return rejected(context,
                    "NODE_NOT_FOUND", "run node is not registered");
            if (!matches(node, command.identity())) return rejected(context,
                    "STALE_ASSIGNMENT", "result belongs to an old assignment");
            if (node.status.terminal() && node.status != NodeExecutionStatus.FAILED_SAFE_TO_RETRY) {
                return new CommandResult(Outcome.IDEMPOTENT, snapshot(context),
                        "node_terminal", null);
            }
            if (command.outcome() == NodeOutcome.IN_DOUBT) {
                node.status = NodeExecutionStatus.IN_DOUBT;
                context.status = RunControlStatus.IN_DOUBT;
                node.safeRetryEvidenceId = null;
            } else if (command.outcome() == NodeOutcome.FAILED_SAFE_TO_RETRY) {
                if (command.safeRetryEvidenceId() == null) return rejected(context,
                        "SAFE_RETRY_EVIDENCE_REQUIRED", "safe retry needs an explicit evidence reference");
                node.status = NodeExecutionStatus.FAILED_SAFE_TO_RETRY;
                node.safeRetryEvidenceId = command.safeRetryEvidenceId();
            } else {
                node.status = switch (command.outcome()) {
                    case SUCCEEDED -> NodeExecutionStatus.SUCCEEDED;
                    case FAILED -> NodeExecutionStatus.FAILED;
                    case CANCELLED -> NodeExecutionStatus.CANCELLED;
                    case FAILED_SAFE_TO_RETRY, IN_DOUBT -> throw new IllegalStateException();
                };
            }
            ControlPlaneEvent.Type type = command.outcome() == NodeOutcome.IN_DOUBT
                    ? ControlPlaneEvent.Type.ERROR : ControlPlaneEvent.Type.AGENT_INSTANCE_RESULT;
            Map<String, String> fields = new HashMap<>();
            fields.put("state", node.status.name());
            fields.put("reasonCode", command.reasonCode());
            if (command.safeRetryEvidenceId() != null) {
                fields.put("safeRetryEvidenceId", command.safeRetryEvidenceId().value());
            }
            RunCheckpoint checkpoint = RunCheckpoint.forNodeOutcome(
                    new StableId("checkpoint-" + UUID.randomUUID()),
                    context.registration.organizationId(), context.registration.runId(),
                    command.nodeId(), null, node.actionDigest,
                    node.route.request().resourceOperation(), node.status.name(),
                    "node result state=" + node.status.name()
                            + ";reasonCode=" + command.reasonCode(), clock.instant());
            if (!record(context, type, node, "run.node.result", fields,
                    "node result recorded", checkpoint)) {
                return rejected(context, "JOURNAL_WRITE_REJECTED", "node result was not recorded");
            }
            completeRunWhenAllNodesTerminal(context);
            return new CommandResult(Outcome.ACCEPTED, snapshot(context),
                    "node_result_recorded", null);
        }
    }

    /**
     * Derives the Run terminal state from durable node outcomes.  A Run is not
     * considered complete merely because one adapter returned a result; all
     * routed nodes must be terminal first.  This keeps the in-memory control
     * view and the journal's RUN_COMPLETED event aligned with the same fact.
     */
    private void completeRunWhenAllNodesTerminal(RunContext context) {
        if (context.status.terminal() || context.nodes.isEmpty()
                || context.registration.expectedNodeIds().isEmpty()
                || context.registration.expectedNodeIds().stream()
                .anyMatch(nodeId -> !context.nodes.containsKey(nodeId))
                || context.nodes.values().stream().anyMatch(node -> !node.status.terminal())) {
            return;
        }
        RunControlStatus next = context.nodes.values().stream()
                .anyMatch(node -> node.status == NodeExecutionStatus.IN_DOUBT)
                ? RunControlStatus.IN_DOUBT
                : context.nodes.values().stream()
                .anyMatch(node -> node.status == NodeExecutionStatus.FAILED)
                ? RunControlStatus.FAILED
                : context.nodes.values().stream()
                .anyMatch(node -> node.status == NodeExecutionStatus.CANCELLED)
                ? RunControlStatus.CANCELLED
                : RunControlStatus.SUCCEEDED;
        context.status = next;
        ControlPlaneEvent.Type eventType = next == RunControlStatus.CANCELLED
                ? ControlPlaneEvent.Type.RUN_CANCELLED : ControlPlaneEvent.Type.RUN_COMPLETED;
        if (!record(context, eventType, null, "run.completed",
                Map.of("phase", next.name(), "reasonCode", "ALL_NODES_TERMINAL"),
                "run reached terminal state")) {
            // The node result is already durable; keeping a non-terminal
            // memory state prevents callers from treating an unjournaled
            // terminal transition as authoritative.  A fresh process will
            // recover the durable Run conservatively as INTERRUPTED.
            context.status = RunControlStatus.RUNNING;
        }
    }

    /** Requests an adapter safe point.  Unsupported safe points fail closed as INTERRUPTED. */
    public CommandResult pause(PauseCommand command) {
        Objects.requireNonNull(command, "pause command must not be null");
        synchronized (lock) {
            RunContext context = find(command.organizationId(), command.runId());
            if (context == null) return rejected(null, "RUN_NOT_FOUND", "run is not registered");
            CommandResult previous = previous(command.organizationId(), command.runId(),
                    command.idempotencyKey(), command.fingerprint());
            if (previous != null) return previous;
            if (context.status == RunControlStatus.PAUSED
                    || context.status == RunControlStatus.INTERRUPTED) {
                return remember(command, new CommandResult(Outcome.IDEMPOTENT, snapshot(context),
                        "pause_already_decided", null));
            }
            if (context.status.terminal()) return remember(command, rejected(context,
                    "RUN_TERMINAL", "terminal run cannot be paused"));
            context.status = RunControlStatus.PAUSING;
            boolean safe = true;
            boolean hadActive = false;
            for (NodeContext node : context.nodes.values()) {
                if (node.route == null || node.status.terminal()) continue;
                hadActive = true;
                Optional<AgentAdapter> adapter = adapters.resolve(node.route.registration().executorId());
                if (adapter.isEmpty()) {
                    safe = false;
                    continue;
                }
                try {
                    AgentAdapter.PauseResult result = adapter.get().pause(new AgentAdapter.PauseRequest(
                            new StableId(command.idempotencyKey().value() + "-" + node.route.instance().agentInstanceId().value()),
                            command.runId(), command.reason(), command.requestedAt()));
                    safe &= result.safePointReached()
                            && (result.status() == AgentAdapter.OperationStatus.CONFIRMED
                            || result.status() == AgentAdapter.OperationStatus.ALREADY_DONE);
                } catch (RuntimeException failure) {
                    safe = false;
                }
            }
            context.status = safe ? RunControlStatus.PAUSED : RunControlStatus.INTERRUPTED;
            if (!safe) revokeActiveRoutes(context, command.requestedAt());
            Map<String, String> fields = Map.of("phase", context.status.name(),
                    "safePoint", Boolean.toString(safe),
                    "activeAdapters", Integer.toString(hadActive ? 1 : 0));
            if (!record(context, ControlPlaneEvent.Type.RUN_PROGRESS, null,
                    "run.pause", fields, safe ? "run paused" : "safe point not proven")) {
                return remember(command, rejected(context, "JOURNAL_WRITE_REJECTED",
                        "pause decision was not recorded"));
            }
            return remember(command, new CommandResult(Outcome.ACCEPTED, snapshot(context),
                    safe ? "PAUSED" : "PAUSE_SAFE_POINT_UNPROVEN"));
        }
    }

    /** Propagates cancellation and reports a timeout rather than claiming success. */
    public CommandResult cancel(CancelCommand command) {
        Objects.requireNonNull(command, "cancel command must not be null");
        synchronized (lock) {
            RunContext context = find(command.organizationId(), command.runId());
            if (context == null) return rejected(null, "RUN_NOT_FOUND", "run is not registered");
            CommandResult previous = previous(command.organizationId(), command.runId(),
                    command.idempotencyKey(), command.fingerprint());
            if (previous != null) return previous;
            if (context.status == RunControlStatus.CANCELLED) {
                return remember(command, new CommandResult(Outcome.IDEMPOTENT, snapshot(context),
                        "CANCEL_ALREADY_CONFIRMED", null));
            }
            if (context.status.terminal()) return remember(command, rejected(context,
                    "RUN_TERMINAL", "terminal run cannot be cancelled"));
            context.status = RunControlStatus.CANCELLING;
            boolean confirmed = true;
            boolean hadActive = false;
            for (NodeContext node : context.nodes.values()) {
                if (node.route == null || node.status.terminal()) continue;
                hadActive = true;
                Optional<AgentAdapter> adapter = adapters.resolve(node.route.registration().executorId());
                boolean nodeConfirmed = false;
                if (adapter.isPresent()) {
                    try {
                        AgentAdapter.CancelResult result = adapter.get().cancel(
                                new AgentAdapter.CancelRequest(
                                        new StableId(command.idempotencyKey().value() + "-"
                                                + node.route.instance().agentInstanceId().value()),
                                        command.runId(), command.reason(), command.requestedAt()));
                        nodeConfirmed = result.confirmed()
                                && (result.status() == AgentAdapter.OperationStatus.CONFIRMED
                                || result.status() == AgentAdapter.OperationStatus.ALREADY_DONE);
                    } catch (RuntimeException ignored) {
                        nodeConfirmed = false;
                    }
                }
                confirmed &= nodeConfirmed;
                if (nodeConfirmed) node.status = NodeExecutionStatus.CANCELLED;
            }
            // A run with no live node has no external adapter that needs confirmation.
            if (!hadActive) confirmed = true;
            context.status = confirmed ? RunControlStatus.CANCELLED : RunControlStatus.INTERRUPTED;
            revokeActiveRoutes(context, command.requestedAt());
            ControlPlaneEvent.Type type = confirmed ? ControlPlaneEvent.Type.RUN_CANCELLED
                    : ControlPlaneEvent.Type.RUN_PROGRESS;
            String reason = confirmed ? "CANCEL_CONFIRMED" : "CANCEL_CONFIRMATION_TIMEOUT";
            if (!record(context, type, null, "run.cancel",
                    Map.of("phase", context.status.name(), "confirmation", confirmed ? "CONFIRMED" : "TIMEOUT"),
                    reason)) {
                return remember(command, rejected(context, "JOURNAL_WRITE_REJECTED",
                        "cancel decision was not recorded"));
            }
            return remember(command, new CommandResult(Outcome.ACCEPTED, snapshot(context), reason));
        }
    }

    /** Transport-neutral command dispatcher used by the injected HTTP route. */
    public CommandResult control(ControlCommand command) {
        Objects.requireNonNull(command, "run control command must not be null");
        return switch (command.action().toUpperCase(java.util.Locale.ROOT)) {
            case "PAUSE" -> pause(new PauseCommand(command.organizationId(), command.runId(),
                    command.idempotencyKey(), command.reason(), command.requestedAt(),
                    command.confirmationTimeout()));
            case "CANCEL" -> cancel(new CancelCommand(command.organizationId(), command.runId(),
                    command.idempotencyKey(), command.reason(), command.requestedAt(),
                    command.confirmationTimeout()));
            default -> rejected(null, "RUN_CONTROL_ACTION_UNSUPPORTED",
                    "run control action is not supported by Local Alpha");
        };
    }

    /** Re-routes only a not-started or explicitly safe-to-retry node. */
    public RouteControlResult manualReassign(ManualReassignCommand command) {
        Objects.requireNonNull(command, "manual reassign command must not be null");
        synchronized (lock) {
            RunContext context = find(command.request().organizationId(), command.request().runId());
            if (context == null) return routeRejected("RUN_NOT_FOUND", "run is not registered");
            NodeContext current = context.nodes.get(command.request().nodeId());
            if (current == null || current.route == null) {
                return routeRejected("NODE_NOT_FOUND", "run node is not registered");
            }
            if (current.status == NodeExecutionStatus.IN_DOUBT) {
                return routeRejected("IN_DOUBT_NOT_RESTARTABLE",
                        "in-doubt side effects must not be rerun");
            }
            if (current.status != NodeExecutionStatus.NOT_STARTED
                    && current.status != NodeExecutionStatus.FAILED_SAFE_TO_RETRY) {
                return routeRejected("NODE_NOT_SAFE_TO_REASSIGN",
                        "node has started and is not proven safe to retry");
            }
            if (current.status == NodeExecutionStatus.FAILED_SAFE_TO_RETRY
                    && current.safeRetryEvidenceId == null) {
                return routeRejected("SAFE_RETRY_EVIDENCE_REQUIRED",
                        "safe retry evidence is missing");
            }
            if (!context.status.acceptsNewLease()) {
                return routeRejected("RUN_NOT_ACCEPTING_LEASE", "run is not accepting reassignment");
            }
            router.cancel(new ExecutorRouter.CancelRequest(command.request().organizationId(),
                    command.request().runId(), command.request().nodeId(),
                    "manual_reassign", command.request().requestedAt()));
            ExecutorRouter.RouteResult routed = router.routeForRunControl(command.request(),
                    command.preferredExecutorId());
            if (routed.outcome() != ExecutorRouter.Outcome.ROUTED
                    && routed.outcome() != ExecutorRouter.Outcome.IDEMPOTENT) {
                return routeRejected(routed.error() == null ? "REASSIGN_REJECTED" : routed.error().code(),
                        routed.error() == null ? "replacement executor was rejected" : routed.error().message());
            }
            NodeContext replacement = new NodeContext(routed.decision());
            context.nodes.put(command.request().nodeId(), replacement);
            if (!record(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS, replacement,
                    "run.node.reassigned", Map.of("state", "NOT_STARTED"),
                    "node manually reassigned")) {
                return routeRejected("JOURNAL_WRITE_REJECTED", "reassignment was not recorded");
            }
            return new RouteControlResult(routed.outcome() == ExecutorRouter.Outcome.IDEMPOTENT
                    ? Outcome.IDEMPOTENT : Outcome.ACCEPTED, routed.decision(), snapshot(context),
                    null, null);
        }
    }

    public CallbackCheck validateCallback(CallbackCheckRequest request) {
        Objects.requireNonNull(request, "callback check must not be null");
        synchronized (lock) {
            RunContext context = find(request.organizationId(), request.runId());
            NodeContext node = context == null ? null : context.nodes.get(request.nodeId());
            if (context == null || node == null) return new CallbackCheck(Outcome.NOT_FOUND,
                    "RUN_OR_NODE_NOT_FOUND");
            if (context.status == RunControlStatus.CANCELLED || context.status == RunControlStatus.INTERRUPTED
                    || node.status == NodeExecutionStatus.IN_DOUBT) {
                return callbackDecision(context, node, Outcome.REJECTED, "CALLBACK_RUN_NOT_ACTIVE");
            }
            Optional<RuntimeAgentLeaseRepository.CallbackValidation> durable =
                    journal.validateRuntimeCallback(new RuntimeAgentLeaseRepository.Callback(
                            request.organizationId(), request.runId(), request.nodeId(),
                            request.agentInstanceId(), request.assignmentLeaseId(),
                            request.policyLeaseId(), request.observedAt()));
            if (durable.isPresent() && !durable.get().accepted()) {
                return callbackDecision(context, node, Outcome.REJECTED,
                        durable.get().reasonCode());
            }
            ExecutorRouter.CallbackResult result = router.validateCallback(new ExecutorRouter.RouteCallback(
                    request.organizationId(), request.runId(), request.nodeId(),
                    request.agentInstanceId(), request.assignmentLeaseId(),
                    request.policyLeaseId(), request.observedAt()));
            String reason = result.error() == null ? null : result.error().code();
            return result.outcome() == ExecutorRouter.Outcome.ACCEPTED
                    ? callbackDecision(context, node, Outcome.ACCEPTED, null)
                    : callbackDecision(context, node, Outcome.REJECTED,
                    reason == null ? "CALLBACK_REJECTED" : reason);
        }
    }

    /** Approval is scoped to the current AgentInstance + lease + optional digest. */
    public ApprovalCheck validateApproval(ApprovalCheckRequest request) {
        Objects.requireNonNull(request, "approval check must not be null");
        synchronized (lock) {
            RunContext context = find(request.organizationId(), request.runId());
            NodeContext node = context == null ? null : context.nodes.get(request.nodeId());
            if (context == null || node == null) return new ApprovalCheck(Outcome.NOT_FOUND,
                    "RUN_OR_NODE_NOT_FOUND");
            if (!matches(node, request.identity())) return approvalDecision(context, node,
                    Outcome.REJECTED, "APPROVAL_OLD_ASSIGNMENT");
            if (context.status == RunControlStatus.CANCELLED || context.status == RunControlStatus.INTERRUPTED
                    || node.status == NodeExecutionStatus.IN_DOUBT) {
                return approvalDecision(context, node, Outcome.REJECTED, "APPROVAL_RUN_NOT_ACTIVE");
            }
            if (node.actionDigest != null && !node.actionDigest.equals(request.actionDigest())) {
                return approvalDecision(context, node, Outcome.REJECTED, "APPROVAL_DIGEST_MISMATCH");
            }
            return approvalDecision(context, node, Outcome.ACCEPTED, null);
        }
    }

    public Optional<RunSnapshot> snapshot(StableId organizationId, StableId runId) {
        synchronized (lock) {
            RunContext context = find(organizationId, runId);
            return context == null ? Optional.empty() : Optional.of(snapshot(context));
        }
    }

    /**
     * Returns the current route fact for one Run node.  Execution callers use
     * this exact decision; they must not reconstruct an Assignment or infer an
     * Executor from an adapter type.
     */
    public Optional<ExecutorRouter.RouteDecision> currentRoute(
            StableId organizationId, StableId runId, StableId nodeId) {
        Objects.requireNonNull(organizationId, "route organization id must not be null");
        Objects.requireNonNull(runId, "route run id must not be null");
        Objects.requireNonNull(nodeId, "route node id must not be null");
        synchronized (lock) {
            RunContext context = find(organizationId, runId);
            NodeContext node = context == null ? null : context.nodes.get(nodeId);
            return node == null || node.route == null
                    ? Optional.empty() : Optional.of(node.route);
        }
    }

    private RunContext find(StableId organizationId, StableId runId) {
        return runs.get(new RunKey(organizationId, runId));
    }

    private static RunControlStatus parseRecoveredStatus(String value) {
        try {
            RunControlStatus parsed = RunControlStatus.valueOf(value);
            // A process restart scan converts a previously running Run to
            // INTERRUPTED before this compatibility facade is composed.
            return parsed == RunControlStatus.RUNNING ? RunControlStatus.INTERRUPTED
                    : parsed;
        } catch (IllegalArgumentException ignored) {
            return RunControlStatus.INTERRUPTED;
        }
    }

    private void revokeActiveRoutes(RunContext context, Instant at) {
        for (NodeContext node : context.nodes.values()) {
            if (node.route == null || node.route.assignmentLease().isRevoked()) continue;
            router.cancel(new ExecutorRouter.CancelRequest(
                    context.registration.organizationId(), context.registration.runId(),
                    node.route.request().nodeId(), "run_control", at));
        }
    }

    private boolean matches(NodeContext node, NodeIdentity identity) {
        return node.route != null
                && node.route.instance().agentInstanceId().equals(identity.agentInstanceId())
                && node.route.assignmentLease().leaseId().equals(identity.assignmentLeaseId())
                && node.route.policyLease().leaseId().equals(identity.policyLeaseId());
    }

    private CallbackCheck callbackDecision(RunContext context, NodeContext node,
                                           Outcome outcome, String reasonCode) {
        String code = reasonCode == null ? "CALLBACK_ACCEPTED" : reasonCode;
        if (!record(context, ControlPlaneEvent.Type.AGENT_INSTANCE_PROGRESS, node,
                "run.callback", Map.of("decision", outcome.name(), "reasonCode", code),
                "adapter callback decision")) {
            return new CallbackCheck(Outcome.REJECTED, "JOURNAL_WRITE_REJECTED");
        }
        return new CallbackCheck(outcome, reasonCode);
    }

    private ApprovalCheck approvalDecision(RunContext context, NodeContext node,
                                           Outcome outcome, String reasonCode) {
        String code = reasonCode == null ? "APPROVAL_ACCEPTED" : reasonCode;
        if (!record(context, ControlPlaneEvent.Type.RUN_APPROVAL_DECIDED, node,
                "run.approval", Map.of("decision", outcome.name(), "reasonCode", code),
                "approval decision evaluated")) {
            return new ApprovalCheck(Outcome.REJECTED, "JOURNAL_WRITE_REJECTED");
        }
        return new ApprovalCheck(outcome, reasonCode);
    }

    private boolean record(RunContext context, ControlPlaneEvent.Type type, NodeContext node,
                           String kind, Map<String, String> fields, String summary) {
        return record(context, type, node, kind, fields, summary, null);
    }

    private boolean record(RunContext context, ControlPlaneEvent.Type type, NodeContext node,
                           String kind, Map<String, String> fields, String summary,
                           RunCheckpoint checkpoint) {
        Instant now = clock.instant();
        StableId org = context.registration.organizationId();
        StableId run = context.registration.runId();
        long sequence = journal.nextSequence(org, run);
        Map<String, String> eventFields = new HashMap<>(fields == null ? Map.of() : fields);
        if (node != null && node.route != null) {
            eventFields.put("assignmentId", node.route.assignment().assignmentId().value());
            eventFields.put("assignmentLeaseId", node.route.assignmentLease().leaseId().value());
            eventFields.put("policyLeaseId", node.route.policyLease().leaseId().value());
            eventFields.put("roleId", node.route.instance().roleId().value());
            eventFields.put("leaseExpiresAt",
                    Long.toString(node.route.assignmentLease().expiresAt().toEpochMilli()));
            if (node.route.instance().parentAgentInstanceId() != null) {
                eventFields.put("parentAgentInstanceId",
                        node.route.instance().parentAgentInstanceId().value());
            }
        }
        EventPayload payload = payload(type, kind, eventFields, summary);
        EventEnvelope event;
        if (node == null) {
            event = new EventEnvelope(SchemaVersion.V1_0, new StableId("event-" + UUID.randomUUID()),
                    type, sequence, now, context.registration.traceId(),
                    payload, org, null, null, null,
                    context.registration.resourceSpaceId(), context.registration.missionId(), run,
                    null, context.registration.policySetId());
        } else {
            event = new EventEnvelope(SchemaVersion.V1_0, new StableId("event-" + UUID.randomUUID()),
                    type, sequence, now, context.registration.traceId(),
                    payload, org,
                    node.route.registration().executorId(), node.route.instance().agentProfileId(),
                    node.route.instance().agentInstanceId(), context.registration.resourceSpaceId(),
                    context.registration.missionId(), run, node.route.request().nodeId(),
                    context.registration.policySetId());
        }
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-" + UUID.randomUUID()), org, run,
                null, null, null, null, null, null, null, null,
                "RUN_CONTROL", summary, now, EvidenceStatus.EVIDENCE_GAP,
                "CONTROL_EVENT_SOURCE_UNLINKED");
        RunControlJournal.AppendResult appended = checkpoint == null
                ? journal.append(event, evidence)
                : journal.append(event, evidence, checkpoint);
        if (!appended.accepted()) return false;
        try {
            publisher.publish(event);
        } catch (RuntimeException ignored) {
            // The durable journal remains the control fact; transport failure is not
            // allowed to cause an unsafe second side effect.
        }
        return true;
    }

    private static EventPayload payload(ControlPlaneEvent.Type type, String kind,
                                        Map<String, String> fields, String summary) {
        Map<String, String> safe = safeFields(fields);
        if (type == ControlPlaneEvent.Type.ERROR) {
            String code = safe.getOrDefault("reasonCode", "RUN_CONTROL_ERROR");
            return new EventPayload.Error(code, requiredText(summary, "error summary"), false, safe);
        }
        return new EventPayload.Data(kind, safe);
    }

    private static Map<String, String> safeFields(Map<String, String> fields) {
        if (fields == null || fields.isEmpty()) return Map.of();
        Map<String, String> copy = new HashMap<>();
        fields.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || value.isBlank()) {
                throw new IllegalArgumentException("control event fields must be non-blank");
            }
            copy.put(key, com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer.redact(value));
        });
        return Map.copyOf(copy);
    }

    private CommandResult previous(StableId organizationId, StableId runId,
                                   StableId idempotencyKey, String fingerprint) {
        CommandKey key = new CommandKey(new RunKey(organizationId, runId), idempotencyKey);
        CommandFingerprint previous = commands.get(key);
        if (previous == null) return null;
            if (!previous.value.equals(fingerprint)) {
                return new CommandResult(Outcome.CONFLICT, null, "IDEMPOTENCY_KEY_CONFLICT",
                        "idempotency key selects another command");
            }
        CommandResult stored = commandResults.get(key);
        if (stored == null) return null;
        if (stored.outcome() == Outcome.ACCEPTED) {
            return new CommandResult(Outcome.IDEMPOTENT, stored.snapshot(),
                    "IDEMPOTENT_REPLAY", stored.message());
        }
        return stored;
    }

    private CommandResult remember(IdempotentCommand command, CommandResult result) {
        CommandKey key = new CommandKey(new RunKey(command.organizationId(), command.runId()),
                command.idempotencyKey());
        commands.putIfAbsent(key, new CommandFingerprint(command.fingerprint()));
        commandResults.putIfAbsent(key, result);
        return result;
    }

    private static CommandResult rejected(RunContext context, String code, String message) {
        return new CommandResult(Outcome.REJECTED, context == null ? null : snapshot(context), code, message);
    }

    private static RouteControlResult routeRejected(String code, String message) {
        return new RouteControlResult(Outcome.REJECTED, null, null, code, message);
    }

    private static RunSnapshot snapshot(RunContext context) {
        Map<StableId, NodeSnapshot> nodes = new HashMap<>();
        context.nodes.forEach((id, node) -> nodes.put(id, new NodeSnapshot(id,
                node.status, node.route == null ? null : node.route.instance().agentProfileId(),
                node.route == null ? null : node.route.instance().agentInstanceId(),
                node.route == null ? null : node.route.registration().executorId(),
                node.route == null ? null : node.route.assignmentLease().leaseId(),
                node.route == null ? null : node.route.policyLease().leaseId(),
                node.route == null ? null : node.route.assignmentLease().expiresAt(),
                node.actionDigest,
                node.route == null ? null : node.route.request().resourceOperation())));
        return new RunSnapshot(context.registration.organizationId(), context.registration.missionId(),
                context.registration.runId(), context.registration.resourceSpaceId(),
                context.status, nodes);
    }

    private record CommandFingerprint(String value) {}

    private interface IdempotentCommand {
        StableId organizationId();
        StableId runId();
        StableId idempotencyKey();
        String fingerprint();
    }

    public record RunRegistration(StableId organizationId, StableId missionId, StableId runId,
                                  StableId resourceSpaceId, StableId policySetId,
                                  String traceId, Instant registeredAt,
                                  List<StableId> expectedNodeIds) {
        public RunRegistration {
            organizationId = Objects.requireNonNull(organizationId);
            missionId = Objects.requireNonNull(missionId);
            runId = Objects.requireNonNull(runId);
            resourceSpaceId = Objects.requireNonNull(resourceSpaceId);
            policySetId = Objects.requireNonNull(policySetId);
            traceId = requiredText(traceId, "trace id");
            registeredAt = Objects.requireNonNull(registeredAt);
            expectedNodeIds = expectedNodeIds == null ? List.of() : List.copyOf(expectedNodeIds);
            expectedNodeIds.forEach(id -> Objects.requireNonNull(id, "expected node id"));
        }

        /** Compatibility constructor for callers that register nodes lazily. */
        public RunRegistration(StableId organizationId, StableId missionId, StableId runId,
                               StableId resourceSpaceId, StableId policySetId,
                               String traceId, Instant registeredAt) {
            this(organizationId, missionId, runId, resourceSpaceId, policySetId,
                    traceId, registeredAt, List.of());
        }
    }

    public record RunSnapshot(StableId organizationId, StableId missionId, StableId runId,
                              StableId resourceSpaceId, RunControlStatus status,
                              Map<StableId, NodeSnapshot> nodes) {
        public RunSnapshot {
            nodes = Map.copyOf(nodes == null ? Map.of() : nodes);
        }
    }

    public record NodeSnapshot(StableId nodeId, NodeExecutionStatus status,
                               StableId agentProfileId, StableId agentInstanceId,
                               StableId executorId,
                               StableId assignmentLeaseId, StableId policyLeaseId,
                               Instant leaseExpiresAt, String actionDigest, String risk) {}

    public record CommandResult(Outcome outcome, RunSnapshot snapshot,
                                String reasonCode, String message) {
        public CommandResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = requiredText(reasonCode, "reason code");
            message = message == null ? "" : message;
        }

        private CommandResult(Outcome outcome, RunSnapshot snapshot, String reasonCode) {
            this(outcome, snapshot, reasonCode, "");
        }
    }

    public record RouteControlResult(Outcome outcome, ExecutorRouter.RouteDecision decision,
                                     RunSnapshot snapshot, String reasonCode, String message) {
        public RouteControlResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = reasonCode == null ? "" : reasonCode;
            message = message == null ? "" : message;
        }
    }

    public record NodeIdentity(StableId organizationId, StableId runId, StableId nodeId,
                               StableId agentInstanceId, StableId assignmentLeaseId,
                               StableId policyLeaseId) {
        public NodeIdentity {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            policyLeaseId = Objects.requireNonNull(policyLeaseId);
        }
    }

    public record ActionBinding(StableId organizationId, StableId runId, StableId nodeId,
                                NodeIdentity identity, String actionDigest) {
        public ActionBinding {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            identity = Objects.requireNonNull(identity);
            actionDigest = requiredText(actionDigest, "action digest");
        }
    }

    public record NodeOutcomeCommand(StableId organizationId, StableId runId, StableId nodeId,
                                     NodeIdentity identity, NodeOutcome outcome,
                                     String reasonCode, StableId safeRetryEvidenceId,
                                     Instant observedAt) {
        public NodeOutcomeCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            identity = Objects.requireNonNull(identity);
            outcome = Objects.requireNonNull(outcome);
            reasonCode = requiredText(reasonCode, "outcome reason code");
            observedAt = Objects.requireNonNull(observedAt);
        }
    }

    public record PauseCommand(StableId organizationId, StableId runId,
                               StableId idempotencyKey, String reason, Instant requestedAt,
                               Duration confirmationTimeout) implements IdempotentCommand {
        public PauseCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            idempotencyKey = Objects.requireNonNull(idempotencyKey);
            reason = requiredText(reason, "pause reason");
            requestedAt = Objects.requireNonNull(requestedAt);
            confirmationTimeout = requireTimeout(confirmationTimeout);
        }

        @Override public String fingerprint() { return "PAUSE|" + reason; }
    }

    public record CancelCommand(StableId organizationId, StableId runId,
                                StableId idempotencyKey, String reason, Instant requestedAt,
                                Duration confirmationTimeout) implements IdempotentCommand {
        public CancelCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            idempotencyKey = Objects.requireNonNull(idempotencyKey);
            reason = requiredText(reason, "cancel reason");
            requestedAt = Objects.requireNonNull(requestedAt);
            confirmationTimeout = requireTimeout(confirmationTimeout);
        }

        @Override public String fingerprint() { return "CANCEL|" + reason; }
    }

    public record ControlCommand(StableId organizationId, StableId runId,
                                 StableId idempotencyKey, String action, String reason,
                                 Instant requestedAt, Duration confirmationTimeout) {
        public ControlCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            idempotencyKey = Objects.requireNonNull(idempotencyKey);
            action = requiredText(action, "control action");
            reason = requiredText(reason, "control reason");
            requestedAt = Objects.requireNonNull(requestedAt);
            confirmationTimeout = requireTimeout(confirmationTimeout);
        }
    }

    public record ManualReassignCommand(ExecutorRouter.RouteRequest request,
                                        StableId preferredExecutorId) {
        public ManualReassignCommand {
            request = Objects.requireNonNull(request);
        }
    }

    public record CallbackCheckRequest(StableId organizationId, StableId runId, StableId nodeId,
                                       StableId agentInstanceId, StableId assignmentLeaseId,
                                       StableId policyLeaseId, Instant observedAt) {
        public CallbackCheckRequest {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            policyLeaseId = Objects.requireNonNull(policyLeaseId);
            observedAt = Objects.requireNonNull(observedAt);
        }
    }

    public record CallbackCheck(Outcome outcome, String reasonCode) {
        public CallbackCheck {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = reasonCode == null ? "" : reasonCode;
        }
    }

    public record ApprovalCheckRequest(StableId organizationId, StableId runId, StableId nodeId,
                                       NodeIdentity identity, String actionDigest,
                                       Instant observedAt) {
        public ApprovalCheckRequest {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            nodeId = Objects.requireNonNull(nodeId);
            identity = Objects.requireNonNull(identity);
            actionDigest = requiredText(actionDigest, "approval action digest");
            observedAt = Objects.requireNonNull(observedAt);
        }
    }

    public record ApprovalCheck(Outcome outcome, String reasonCode) {
        public ApprovalCheck {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = reasonCode == null ? "" : reasonCode;
        }
    }

    private static Duration requireTimeout(Duration value) {
        Objects.requireNonNull(value, "confirmation timeout must not be null");
        if (value.isZero() || value.isNegative() || value.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("confirmation timeout must be between 1ns and 5m");
        }
        return value;
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
