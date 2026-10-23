package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.CanonicalRunManifest;
import com.ouisani.aios.core.controlplane.domain.mission.RunNode;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Canonical RunNode application boundary.
 *
 * <p>Every node is resolved before the workflow engine is called.  A missing
 * candidate never reaches the engine and never falls back to a process-wide
 * Agent.  The in-process idempotency map protects the side-effect boundary;
 * durable command deduplication remains owned by the Run repository.</p>
 */
public final class CanonicalWorkflowApplicationService {

    private final ExecutorRouter router;
    private final WorkflowEnginePort workflowEngine;
    private final Clock clock;
    private final Object lock = new Object();
    private final Map<StableId, LaunchResult> byIdempotencyKey = new HashMap<>();

    public CanonicalWorkflowApplicationService(ExecutorRouter router,
                                               WorkflowEnginePort workflowEngine,
                                               Clock clock) {
        this.router = Objects.requireNonNull(router, "executor router must not be null");
        this.workflowEngine = Objects.requireNonNull(workflowEngine,
                "workflow engine port must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public LaunchResult launch(CanonicalRunManifest manifest) {
        return launch(manifest, null);
    }

    /**
     * Launches with explicit canonical task-sender context.  The context is
     * optional only for source compatibility: a legacy WorkflowEngine that
     * receives null must fail closed before emitting a task handoff.
     */
    public LaunchResult launch(CanonicalRunManifest manifest,
                               WorkflowEnginePort.CanonicalExecutionContext context) {
        Objects.requireNonNull(manifest, "canonical run manifest must not be null");
        synchronized (lock) {
            LaunchResult previous = byIdempotencyKey.get(manifest.idempotencyKey());
            if (previous != null) return previous.idempotent();

            Map<StableId, ExecutorRouter.RouteDecision> decisions = new LinkedHashMap<>();
            for (RunNode node : manifest.nodes()) {
                ExecutorRouter.RouteResult routed = router.route(routeRequest(manifest, node));
                if (routed.outcome() == ExecutorRouter.Outcome.IDEMPOTENT
                        || routed.outcome() == ExecutorRouter.Outcome.ROUTED) {
                    decisions.put(node.nodeId(), routed.decision());
                    continue;
                }

                // A partially routed manifest must not be handed to the legacy
                // engine. Revoke any leases already issued in this attempt.
                cancel(decisions, manifest, "route_rejected:" + safeCode(routed));
                LaunchResult blocked = new LaunchResult(Status.BLOCKED, manifest.runId(),
                        safeCode(routed), safeMessage(routed), Map.copyOf(decisions));
                byIdempotencyKey.put(manifest.idempotencyKey(), blocked);
                return blocked;
            }

            WorkflowEnginePort.ExecutionResult execution;
            try {
                execution = workflowEngine.execute(manifest,
                        WorkflowEnginePort.immutableAssignments(decisions), context);
            } catch (RuntimeException failure) {
                cancel(decisions, manifest, "workflow_engine_exception");
                LaunchResult rejected = new LaunchResult(Status.REJECTED, manifest.runId(),
                        "WORKFLOW_ENGINE_REJECTED", "workflow engine rejected the canonical run",
                        Map.copyOf(decisions));
                byIdempotencyKey.put(manifest.idempotencyKey(), rejected);
                return rejected;
            }
            if (execution == null || !execution.accepted()) {
                cancel(decisions, manifest, "workflow_engine_rejected");
                LaunchResult rejected = new LaunchResult(Status.REJECTED, manifest.runId(),
                        execution == null ? "WORKFLOW_ENGINE_CONTRACT_INVALID" : execution.code(),
                        execution == null ? "workflow engine returned no result" : execution.message(),
                        Map.copyOf(decisions));
                byIdempotencyKey.put(manifest.idempotencyKey(), rejected);
                return rejected;
            }
            LaunchResult started = new LaunchResult(Status.STARTED, manifest.runId(),
                    execution.code(), execution.message(), Map.copyOf(decisions));
            byIdempotencyKey.put(manifest.idempotencyKey(), started);
            return started;
        }
    }

    private ExecutorRouter.RouteRequest routeRequest(CanonicalRunManifest manifest, RunNode node) {
        return new ExecutorRouter.RouteRequest(
                derivedId("route", manifest.idempotencyKey(), node.nodeId()),
                manifest.organizationId(), manifest.missionId(), manifest.runId(), node.nodeId(),
                manifest.agentProfileId(), derivedId("instance", manifest.runId(), node.nodeId()),
                derivedId("assignment-lease", manifest.runId(), node.nodeId()),
                derivedId("policy-lease", manifest.runId(), node.nodeId()),
                manifest.policyBindingId(), manifest.resourceSpaceId(), manifest.policySet(),
                node.resourceOperation(), manifest.protocolVersion(), node.capabilityRequirements(),
                manifest.leaseDuration(), manifest.traceId(), requestedAt(), manifest.budget(),
                node.roleId());
    }

    private Instant requestedAt() {
        return clock.instant();
    }

    private void cancel(Map<StableId, ExecutorRouter.RouteDecision> decisions,
                        CanonicalRunManifest manifest, String reason) {
        Instant at = requestedAt();
        decisions.forEach((nodeId, ignored) -> router.cancel(new ExecutorRouter.CancelRequest(
                manifest.organizationId(), manifest.runId(), nodeId, reason, at)));
    }

    private static String safeCode(ExecutorRouter.RouteResult result) {
        return result.error() == null ? "ROUTE_REJECTED" : result.error().code();
    }

    private static String safeMessage(ExecutorRouter.RouteResult result) {
        return result.error() == null ? "canonical node was not routed" : result.error().message();
    }

    private static StableId derivedId(String prefix, StableId first, StableId second) {
        String source = prefix + "|" + first.value() + "|" + second.value();
        return new StableId(prefix + "-" + UUID.nameUUIDFromBytes(
                source.getBytes(StandardCharsets.UTF_8)));
    }

    public enum Status {
        STARTED,
        IDEMPOTENT,
        BLOCKED,
        REJECTED
    }

    public record LaunchResult(
            Status status,
            StableId runId,
            String code,
            String message,
            Map<StableId, ExecutorRouter.RouteDecision> decisions
    ) {
        public LaunchResult {
            status = Objects.requireNonNull(status, "launch status must not be null");
            runId = Objects.requireNonNull(runId, "launch run id must not be null");
            code = requiredText(code, "launch code");
            message = requiredText(message, "launch message");
            decisions = WorkflowEnginePort.immutableAssignments(decisions);
        }

        private LaunchResult idempotent() {
            return new LaunchResult(Status.IDEMPOTENT, runId, code, message, decisions);
        }

        public boolean accepted() {
            return status == Status.STARTED || status == Status.IDEMPOTENT;
        }

        private static String requiredText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }
    }
}
