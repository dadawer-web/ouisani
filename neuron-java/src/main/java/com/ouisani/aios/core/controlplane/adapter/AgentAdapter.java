package com.ouisani.aios.core.controlplane.adapter;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.CapabilityDescriptor;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.operation.CanonicalGovernanceContext;
import com.ouisani.aios.core.controlplane.domain.organization.ExecutorAssignment;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Transport-neutral Preview port for an Executor that runs an Agent.
 *
 * <p>The nested records are the stable, immutable protocol DTOs.  This port
 * deliberately knows neither how an Agent runs nor where a control-plane
 * command came from.  Implementations must make every operation idempotent
 * using the request idempotency key and must return structured failures.</p>
 */
public interface AgentAdapter {

    SchemaVersion PREVIEW_VERSION = SchemaVersion.V1_0;

    AdapterDescription describe();

    AdapterHealth health(Instant observedAt);

    StartResult start(StartRequest request);

    List<AdapterEvent> events(EventCursor cursor);

    /**
     * Run-scoped event view used by the control plane.  The original
     * adapter-level stream remains compatible for legacy consumers, while a
     * caller that owns a Run must never receive another Run's events.
     */
    default List<AdapterEvent> events(StableId runId, EventCursor cursor) {
        Objects.requireNonNull(runId, "event run id must not be null");
        EventCursor effective = cursor == null ? EventCursor.initial() : cursor;
        return events(effective).stream()
                .filter(event -> runId.equals(event.envelope().runId()))
                .toList();
    }

    CancelResult cancel(CancelRequest request);

    /**
     * Requests that an active run stop at an adapter-defined safe point.
     *
     * <p>This is deliberately separate from checkpoint/resume.  Adapters
     * which cannot prove a safe point inherit a fail-closed result and must
     * never be reported as PAUSED by the control plane.</p>
     */
    default PauseResult pause(PauseRequest request) {
        Objects.requireNonNull(request, "pause request must not be null");
        return new PauseResult(OperationStatus.REJECTED, request.runId(), false,
                new StructuredError("SAFE_POINT_UNSUPPORTED",
                        "adapter does not support safe-point pause", false, Map.of()));
    }

    OperationResult checkpoint(CheckpointRequest request);

    OperationResult resume(ResumeRequest request);

    AdapterResult result(StableId runId);

    /**
     * Result boundary carrying the verified canonical governance context.
     *
     * <p>Existing Preview adapters keep their source-compatible result
     * implementation through the default bridge.  Adapters which defer an
     * external operation until the control plane has consumed an approval may
     * override this method and reject a missing or mismatched context.  The
     * application boundary always prefers this overload after Action Ledger
     * claim and approval consumption.</p>
     */
    default AdapterResult result(StableId runId,
                                 CanonicalGovernanceContext governanceContext) {
        return result(runId);
    }

    enum CapabilityFlag {
        EVENTS,
        CANCEL,
        SAFE_POINT,
        CHECKPOINT,
        RESUME,
        /** Explicit proof that Resume is limited to a read-only continuation. */
        READ_ONLY_RESUME
    }

    enum HealthState {
        STARTING,
        AVAILABLE,
        DEGRADED,
        OFFLINE,
        QUARANTINED
    }

    enum AdapterRunState {
        STARTING,
        RUNNING,
        CANCELLING,
        SUCCEEDED,
        CANCELLED,
        FAILED,
        REJECTED;

        public boolean terminal() {
            return this == SUCCEEDED || this == CANCELLED
                    || this == FAILED || this == REJECTED;
        }

        public boolean canTransitionTo(AdapterRunState target) {
            Objects.requireNonNull(target, "target state must not be null");
            return switch (this) {
                case STARTING -> target == RUNNING || target == CANCELLED
                        || target == FAILED || target == REJECTED;
                case RUNNING -> target == CANCELLING || target == SUCCEEDED
                        || target == CANCELLED || target == FAILED;
                case CANCELLING -> target == CANCELLED || target == FAILED;
                case SUCCEEDED, CANCELLED, FAILED, REJECTED -> false;
            };
        }
    }

    enum OperationStatus {
        ACCEPTED,
        CONFIRMED,
        ALREADY_DONE,
        REJECTED,
        CONFLICT,
        NOT_FOUND
    }

    enum ResultStatus {
        RUNNING,
        SUCCEEDED,
        CANCELLED,
        FAILED,
        REJECTED
    }

    record AdapterDescription(
            StableId executorId,
            String adapterType,
            SchemaVersion protocolVersion,
            List<CapabilityDescriptor> capabilities,
            Set<CapabilityFlag> flags,
            AdapterLimits limits,
            GovernanceLevel governanceLevel
    ) {
        public AdapterDescription {
            executorId = Objects.requireNonNull(executorId, "executor id must not be null");
            adapterType = requiredText(adapterType, "adapter type");
            protocolVersion = Objects.requireNonNull(protocolVersion,
                    "protocol version must not be null");
            capabilities = immutableList(capabilities, "capability");
            flags = immutableSet(flags, "capability flag");
            limits = Objects.requireNonNull(limits, "adapter limits must not be null");
            governanceLevel = Objects.requireNonNull(governanceLevel,
                    "governance level must not be null");
        }
    }

    record AdapterLimits(int maxConcurrentRuns, int maxEventBatch, long maxBudgetMillis) {
        public AdapterLimits {
            if (maxConcurrentRuns < 1 || maxEventBatch < 1 || maxBudgetMillis < 1) {
                throw new IllegalArgumentException("adapter limits must be positive");
            }
        }
    }

    record AdapterHealth(
            HealthState state,
            double load,
            Instant observedAt,
            String message
    ) {
        public AdapterHealth {
            state = Objects.requireNonNull(state, "health state must not be null");
            if (!Double.isFinite(load) || load < 0 || load > 1) {
                throw new IllegalArgumentException("health load must be between 0 and 1");
            }
            observedAt = Objects.requireNonNull(observedAt, "health observedAt must not be null");
            message = message == null ? "" : message;
        }
    }

    record Budget(long maxDurationMillis, int maxActions, long maxOutputBytes) {
        public Budget {
            if (maxDurationMillis < 1 || maxActions < 1 || maxOutputBytes < 1) {
                throw new IllegalArgumentException("budget values must be positive");
            }
        }
    }

    record ResourceScope(
            ResourceSpaceRef resourceSpace,
            PolicySetRef policySet,
            Set<String> permissions
    ) {
        public ResourceScope {
            resourceSpace = Objects.requireNonNull(resourceSpace,
                    "resource space must not be null");
            policySet = Objects.requireNonNull(policySet, "policy set must not be null");
            permissions = immutableTextSet(permissions, "permission");
        }
    }

    record StartRequest(
            StableId idempotencyKey,
            StableId runId,
            ExecutorAssignment assignment,
            AssignmentLease lease,
            AgentInstanceRef agentInstance,
            Budget budget,
            ResourceScope resourceScope,
            Map<String, String> inputs,
            Instant requestedAt,
            StableId nodeId,
            CanonicalGovernanceContext governanceContext
    ) {
        /** Source-compatible constructor for adapters that predate node scope. */
        public StartRequest(StableId idempotencyKey, StableId runId,
                            ExecutorAssignment assignment, AssignmentLease lease,
                            AgentInstanceRef agentInstance, Budget budget,
                            ResourceScope resourceScope, Map<String, String> inputs,
                            Instant requestedAt) {
            this(idempotencyKey, runId, assignment, lease, agentInstance, budget,
                    resourceScope, inputs, requestedAt, null, null);
        }

        /** Source-compatible constructor for callers that provide node scope. */
        public StartRequest(StableId idempotencyKey, StableId runId,
                            ExecutorAssignment assignment, AssignmentLease lease,
                            AgentInstanceRef agentInstance, Budget budget,
                            ResourceScope resourceScope, Map<String, String> inputs,
                            Instant requestedAt, StableId nodeId) {
            this(idempotencyKey, runId, assignment, lease, agentInstance, budget,
                    resourceScope, inputs, requestedAt, nodeId, null);
        }

        public StartRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "start idempotency key must not be null");
            runId = Objects.requireNonNull(runId, "run id must not be null");
            assignment = Objects.requireNonNull(assignment, "assignment must not be null");
            lease = Objects.requireNonNull(lease, "lease must not be null");
            agentInstance = Objects.requireNonNull(agentInstance,
                    "agent instance must not be null");
            budget = Objects.requireNonNull(budget, "budget must not be null");
            resourceScope = Objects.requireNonNull(resourceScope,
                    "resource scope must not be null");
            inputs = immutableMap(inputs, "input");
            requestedAt = Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        }
    }

    record StartResult(
            OperationStatus status,
            StableId runId,
            AdapterRunState state,
            StructuredError error
    ) {
        public StartResult {
            status = Objects.requireNonNull(status, "start status must not be null");
            runId = Objects.requireNonNull(runId, "start run id must not be null");
            state = Objects.requireNonNull(state, "start state must not be null");
            if (status == OperationStatus.REJECTED || status == OperationStatus.CONFLICT) {
                error = Objects.requireNonNull(error, "rejected start must include an error");
            }
        }

        public boolean accepted() {
            return status == OperationStatus.ACCEPTED || status == OperationStatus.ALREADY_DONE;
        }
    }

    record EventCursor(long sequence, String token) {
        public EventCursor {
            if (sequence < 0) throw new IllegalArgumentException("cursor sequence must not be negative");
            token = token == null ? "" : token;
        }

        public static EventCursor initial() {
            return new EventCursor(0, "");
        }
    }

    record AdapterEvent(
            EventCursor cursor,
            EventEnvelope envelope,
            AdapterRunState state,
            String message,
            ActionRequest actionRequest
    ) {
        public AdapterEvent {
            cursor = Objects.requireNonNull(cursor, "event cursor must not be null");
            envelope = Objects.requireNonNull(envelope, "event envelope must not be null");
            state = Objects.requireNonNull(state, "event state must not be null");
            message = message == null ? "" : message;
        }
    }

    record ActionRequest(
            StableId actionId,
            StableId idempotencyKey,
            StableId capabilityId,
            String operation,
            String actionDigest,
            Map<String, String> inputSummary
    ) {
        public ActionRequest {
            actionId = Objects.requireNonNull(actionId, "action id must not be null");
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "action idempotency key must not be null");
            capabilityId = Objects.requireNonNull(capabilityId,
                    "action capability id must not be null");
            operation = requiredText(operation, "action operation");
            actionDigest = requiredText(actionDigest, "action digest");
            inputSummary = immutableMap(inputSummary, "action input");
        }
    }

    record CancelRequest(
            StableId idempotencyKey,
            StableId runId,
            String reason,
            Instant requestedAt
    ) {
        public CancelRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "cancel idempotency key must not be null");
            runId = Objects.requireNonNull(runId, "cancel run id must not be null");
            reason = requiredText(reason, "cancel reason");
            requestedAt = Objects.requireNonNull(requestedAt, "cancel requestedAt must not be null");
        }
    }

    record CancelResult(
            OperationStatus status,
            StableId runId,
            boolean confirmed,
            StructuredError error
    ) {
        public CancelResult {
            status = Objects.requireNonNull(status, "cancel status must not be null");
            runId = Objects.requireNonNull(runId, "cancel run id must not be null");
        }
    }

    record PauseRequest(
            StableId idempotencyKey,
            StableId runId,
            String reason,
            Instant requestedAt
    ) {
        public PauseRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "pause idempotency key must not be null");
            runId = Objects.requireNonNull(runId, "pause run id must not be null");
            reason = requiredText(reason, "pause reason");
            requestedAt = Objects.requireNonNull(requestedAt,
                    "pause requestedAt must not be null");
        }
    }

    record PauseResult(
            OperationStatus status,
            StableId runId,
            boolean safePointReached,
            StructuredError error
    ) {
        public PauseResult {
            status = Objects.requireNonNull(status, "pause status must not be null");
            runId = Objects.requireNonNull(runId, "pause run id must not be null");
            if (safePointReached && status != OperationStatus.CONFIRMED
                    && status != OperationStatus.ALREADY_DONE) {
                throw new IllegalArgumentException(
                        "safe point requires confirmed or already-done pause status");
            }
        }
    }

    record CheckpointRequest(
            StableId idempotencyKey,
            StableId runId,
            StableId checkpointId,
            Instant requestedAt
    ) {
        public CheckpointRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "checkpoint idempotency key must not be null");
            runId = Objects.requireNonNull(runId, "checkpoint run id must not be null");
            checkpointId = Objects.requireNonNull(checkpointId,
                    "checkpoint id must not be null");
            requestedAt = Objects.requireNonNull(requestedAt, "checkpoint requestedAt must not be null");
        }
    }

    record ResumeRequest(
            StableId idempotencyKey,
            StableId runId,
            StableId checkpointId,
            Instant requestedAt
    ) {
        public ResumeRequest {
            idempotencyKey = Objects.requireNonNull(idempotencyKey,
                    "resume idempotency key must not be null");
            runId = Objects.requireNonNull(runId, "resume run id must not be null");
            checkpointId = Objects.requireNonNull(checkpointId,
                    "resume checkpoint id must not be null");
            requestedAt = Objects.requireNonNull(requestedAt, "resume requestedAt must not be null");
        }
    }

    record OperationResult(
            OperationStatus status,
            StableId runId,
            StableId referenceId,
            StructuredError error
    ) {
        public OperationResult {
            status = Objects.requireNonNull(status, "operation status must not be null");
            runId = Objects.requireNonNull(runId, "operation run id must not be null");
        }

        public boolean successful() {
            return status == OperationStatus.ACCEPTED || status == OperationStatus.CONFIRMED
                    || status == OperationStatus.ALREADY_DONE;
        }
    }

    record AdapterResult(
            StableId runId,
            ResultStatus status,
            String summary,
            List<ArtifactRef> artifacts,
            List<EvidenceRef> evidence,
            StructuredError error,
            UsageReport usage,
            BudgetReport budget
    ) {
        /** Source-compatible constructor for adapters that do not report usage. */
        public AdapterResult(StableId runId, ResultStatus status, String summary,
                             List<ArtifactRef> artifacts, List<EvidenceRef> evidence,
                             StructuredError error) {
            this(runId, status, summary, artifacts, evidence, error, null, null);
        }

        public AdapterResult {
            runId = Objects.requireNonNull(runId, "result run id must not be null");
            status = Objects.requireNonNull(status, "result status must not be null");
            summary = summary == null ? "" : summary;
            artifacts = immutableList(artifacts, "artifact");
            evidence = immutableList(evidence, "evidence");
        }
    }

    /** Provider-reported usage; absence means UNKNOWN, never an estimate. */
    record UsageReport(long inputTokens, long outputTokens, BigDecimal cost, String currency) {
        public UsageReport {
            if (inputTokens < 0 || outputTokens < 0 || (cost != null && cost.signum() < 0)) {
                throw new IllegalArgumentException("usage report values must be non-negative");
            }
            if (cost != null) currency = requiredText(currency, "usage currency");
            else if (currency != null && currency.isBlank()) currency = null;
        }
    }

    /** Action budget snapshot reported by the adapter for one Run. */
    record BudgetReport(long usedActions, long actionLimit, String currency) {
        public BudgetReport {
            if (usedActions < 0 || actionLimit < 0) {
                throw new IllegalArgumentException("budget report values must be non-negative");
            }
            currency = requiredText(currency, "budget currency");
        }
    }

    record ArtifactRef(StableId artifactId, String kind, String locator, String digest,
                       long size) {
        /** Source-compatible constructor for adapters that predate size reporting. */
        public ArtifactRef(StableId artifactId, String kind, String locator, String digest) {
            this(artifactId, kind, locator, digest, -1L);
        }

        public ArtifactRef {
            artifactId = Objects.requireNonNull(artifactId, "artifact id must not be null");
            kind = requiredText(kind, "artifact kind");
            locator = requiredText(locator, "artifact locator");
            digest = requiredText(digest, "artifact digest");
            if (size < -1L) {
                throw new IllegalArgumentException("artifact size must be -1 or non-negative");
            }
        }
    }

    record EvidenceRef(StableId evidenceId, String kind, String digest) {
        public EvidenceRef {
            evidenceId = Objects.requireNonNull(evidenceId, "evidence id must not be null");
            kind = requiredText(kind, "evidence kind");
            digest = requiredText(digest, "evidence digest");
        }
    }

    record StructuredError(
            String code,
            String message,
            boolean retryable,
            Map<String, String> details
    ) {
        public StructuredError {
            code = requiredText(code, "error code");
            message = requiredText(message, "error message");
            details = immutableMap(details, "error detail");
        }
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }

    private static <T> List<T> immutableList(List<T> values, String field) {
        if (values == null || values.isEmpty()) return List.of();
        List<T> copy = List.copyOf(values);
        copy.forEach(value -> Objects.requireNonNull(value, field + " must not be null"));
        return copy;
    }

    private static <T> Set<T> immutableSet(Set<T> values, String field) {
        if (values == null || values.isEmpty()) return Set.of();
        Set<T> copy = Set.copyOf(values);
        copy.forEach(value -> Objects.requireNonNull(value, field + " must not be null"));
        return copy;
    }

    private static Set<String> immutableTextSet(Set<String> values, String field) {
        Set<String> copy = immutableSet(values, field);
        copy.forEach(value -> requiredText(value, field));
        return copy;
    }

    private static Map<String, String> immutableMap(Map<String, String> values, String field) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, String> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            copy.put(requiredText(key, field + " key"),
                    Objects.requireNonNull(value, field + " value must not be null"));
        });
        return Map.copyOf(copy);
    }
}
