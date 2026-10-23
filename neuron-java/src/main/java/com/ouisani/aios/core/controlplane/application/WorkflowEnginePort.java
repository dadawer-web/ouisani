package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.mcp.SubAgentSkillExecutionPort;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.mission.CanonicalRunManifest;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Application port for the legacy-compatible workflow execution boundary.
 * Implementations receive only a canonical manifest and router decisions.
 */
@FunctionalInterface
public interface WorkflowEnginePort {

    ExecutionResult execute(CanonicalRunManifest manifest,
                            Map<StableId, ExecutorRouter.RouteDecision> assignments);

    /**
     * Canonical sender context for legacy workflow compatibility execution.
     * The old two-argument port remains source-compatible, but it deliberately
     * carries no identity/delegation facts and therefore cannot emit a task
     * handoff through the migrated sender.
     */
    default ExecutionResult execute(CanonicalRunManifest manifest,
                                    Map<StableId, ExecutorRouter.RouteDecision> assignments,
                                    CanonicalExecutionContext context) {
        return execute(manifest, assignments);
    }

    /** Explicit Run/identity/delegation facts required by WorkflowEngine task dispatch. */
    record CanonicalExecutionContext(
            StableId organizationId,
            StableId runId,
            StableId planVersionId,
            StableId sourceAgentInstanceId,
            StableId delegationId,
            StableId correlationId,
            Instant createdAt,
            Map<StableId, HandoffGrant> grants,
            Map<StableId, SubAgentSkillExecutionPort> skillExecutors
    ) {
        /** Source-compatible context without a SubAgent skill binding. */
        public CanonicalExecutionContext(
                StableId organizationId,
                StableId runId,
                StableId planVersionId,
                StableId sourceAgentInstanceId,
                StableId delegationId,
                StableId correlationId,
                Instant createdAt,
                Map<StableId, HandoffGrant> grants) {
            this(organizationId, runId, planVersionId, sourceAgentInstanceId,
                    delegationId, correlationId, createdAt, grants, Map.of());
        }

        public CanonicalExecutionContext {
            organizationId = Objects.requireNonNull(organizationId,
                    "workflow context organization id must not be null");
            runId = Objects.requireNonNull(runId,
                    "workflow context run id must not be null");
            planVersionId = Objects.requireNonNull(planVersionId,
                    "workflow context plan version id must not be null");
            sourceAgentInstanceId = Objects.requireNonNull(sourceAgentInstanceId,
                    "workflow context source agent instance must not be null");
            delegationId = Objects.requireNonNull(delegationId,
                    "workflow context delegation id must not be null");
            correlationId = Objects.requireNonNull(correlationId,
                    "workflow context correlation id must not be null");
            createdAt = Objects.requireNonNull(createdAt,
                    "workflow context createdAt must not be null");
            if (grants == null || grants.isEmpty()) {
                throw new IllegalArgumentException("workflow context must contain task grants");
            }
            LinkedHashMap<StableId, HandoffGrant> copy = new LinkedHashMap<>();
            grants.forEach((nodeId, grant) -> copy.put(
                    Objects.requireNonNull(nodeId, "workflow grant node id must not be null"),
                    Objects.requireNonNull(grant, "workflow grant must not be null")));
            grants = Map.copyOf(copy);

            LinkedHashMap<StableId, SubAgentSkillExecutionPort> executors = new LinkedHashMap<>();
            if (skillExecutors != null) {
                skillExecutors.forEach((nodeId, executor) -> executors.put(
                        Objects.requireNonNull(nodeId,
                                "workflow skill executor node id must not be null"),
                        Objects.requireNonNull(executor,
                                "workflow skill executor must not be null")));
            }
            if (!grants.keySet().containsAll(executors.keySet())) {
                throw new IllegalArgumentException(
                        "workflow skill executor must have a task grant");
            }
            skillExecutors = Map.copyOf(executors);
        }

        public HandoffGrant grantFor(StableId nodeId) {
            return grants.get(nodeId);
        }

        /** Returns the explicitly injected per-node skill boundary or DENY. */
        public SubAgentSkillExecutionPort skillExecutorFor(StableId nodeId) {
            return skillExecutors.getOrDefault(nodeId,
                    SubAgentSkillExecutionPort.failClosed());
        }

        public boolean matches(CanonicalRunManifest manifest) {
            return manifest != null
                    && organizationId.equals(manifest.organizationId())
                    && runId.equals(manifest.runId())
                    && grants.keySet().containsAll(manifest.nodes().stream()
                    .map(com.ouisani.aios.core.controlplane.domain.mission.RunNode::nodeId)
                    .toList())
                    && grants.values().stream().allMatch(grant ->
                    grant.resourceScope().resourceSpace().resourceSpaceId()
                            .equals(manifest.resourceSpaceId()));
        }
    }

    /** Per-node, least-privilege handoff grant; no natural language can widen it. */
    record HandoffGrant(long sequence,
                        Set<String> allowedCapabilities,
                        DelegationResourceScope resourceScope,
                        Instant expiresAt) {
        public HandoffGrant {
            if (sequence < 1) throw new IllegalArgumentException(
                    "workflow handoff sequence must be positive");
            if (allowedCapabilities == null || allowedCapabilities.isEmpty()) {
                throw new IllegalArgumentException(
                        "workflow handoff capabilities must not be empty");
            }
            allowedCapabilities = Set.copyOf(allowedCapabilities);
            allowedCapabilities.forEach(value -> {
                if (value == null || value.isBlank() || !value.equals(value.trim())) {
                    throw new IllegalArgumentException("workflow handoff capability is invalid");
                }
            });
            resourceScope = Objects.requireNonNull(resourceScope,
                    "workflow handoff resource scope must not be null");
            expiresAt = Objects.requireNonNull(expiresAt,
                    "workflow handoff expiry must not be null");
            if (!expiresAt.isAfter(Instant.EPOCH)) {
                throw new IllegalArgumentException("workflow handoff expiry must be valid");
            }
        }
    }

    enum Status {
        ACCEPTED,
        IDEMPOTENT,
        REJECTED
    }

    record ExecutionResult(Status status, String code, String message) {
        public ExecutionResult {
            status = Objects.requireNonNull(status, "workflow execution status must not be null");
            code = requiredText(code, "workflow execution code");
            message = requiredText(message, "workflow execution message");
        }

        public boolean accepted() {
            return status == Status.ACCEPTED || status == Status.IDEMPOTENT;
        }

        public static ExecutionResult acceptedResult() {
            return new ExecutionResult(Status.ACCEPTED, "RUN_ACCEPTED",
                    "canonical run accepted by workflow engine");
        }

        public static ExecutionResult rejected(String code, String message) {
            return new ExecutionResult(Status.REJECTED, code, message);
        }

        private static String requiredText(String value, String field) {
            String result = Objects.requireNonNull(value, field + " must not be null");
            if (result.isBlank() || !result.equals(result.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return result;
        }
    }

    /** Defensive copy helper for compatibility implementations. */
    static Map<StableId, ExecutorRouter.RouteDecision> immutableAssignments(
            Map<StableId, ExecutorRouter.RouteDecision> assignments) {
        if (assignments == null || assignments.isEmpty()) return Map.of();
        Map<StableId, ExecutorRouter.RouteDecision> copy = new LinkedHashMap<>();
        assignments.forEach((nodeId, decision) -> {
            copy.put(Objects.requireNonNull(nodeId, "assignment node id must not be null"),
                    Objects.requireNonNull(decision, "assignment decision must not be null"));
        });
        return Map.copyOf(copy);
    }
}
