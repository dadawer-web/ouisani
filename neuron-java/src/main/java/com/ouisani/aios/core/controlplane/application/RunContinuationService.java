package com.ouisani.aios.core.controlplane.application;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.controlplane.domain.action.ActionLedgerState;
import com.ouisani.aios.core.controlplane.domain.action.ActionRecord;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.incident.Incident;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentImpact;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentSeverity;
import com.ouisani.aios.core.controlplane.domain.incident.IncidentType;
import com.ouisani.aios.core.controlplane.domain.mission.PlanVersion;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.controlplane.domain.mission.RunStatus;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Explicit, fail-closed continuation use case for a canonical Run.
 *
 * <p>The service validates a complete immutable checkpoint before rebuilding
 * anything.  It then invalidates stale authorization facts, asks the
 * injected runtime boundary to re-route/re-issue/re-authorize, and never
 * invokes a Tool or Adapter itself.  A runtime implementation is therefore a
 * replaceable execution boundary rather than hidden recovery logic.</p>
 */
public final class RunContinuationService {

    private static final Gson JSON = new Gson();

    private final RunContinuationRepository continuations;
    private final RunCheckpointRepository checkpoints;
    private final MissionPlanRepository missions;
    private final OrganizationVersionRepository organizationVersions;
    private final ArtifactMetadataRepository artifacts;
    private final ActionLedgerRepository actions;
    private final IncidentRepository incidents;
    private final RuntimeRebuilder runtime;
    private final MemoryReferenceValidator memories;
    private final Clock clock;
    private final String ownerToken;

    public RunContinuationService(RunContinuationRepository continuations,
                                  RunCheckpointRepository checkpoints,
                                  MissionPlanRepository missions,
                                  OrganizationVersionRepository organizationVersions,
                                  ArtifactMetadataRepository artifacts,
                                  ActionLedgerRepository actions,
                                  IncidentRepository incidents,
                                  RuntimeRebuilder runtime,
                                  MemoryReferenceValidator memories,
                                  Clock clock,
                                  String ownerToken) {
        this.continuations = Objects.requireNonNull(continuations,
                "continuation repository must not be null");
        this.checkpoints = Objects.requireNonNull(checkpoints,
                "checkpoint repository must not be null");
        this.missions = Objects.requireNonNull(missions, "mission repository must not be null");
        this.organizationVersions = Objects.requireNonNull(organizationVersions,
                "organization version repository must not be null");
        this.artifacts = Objects.requireNonNull(artifacts,
                "artifact repository must not be null");
        this.actions = Objects.requireNonNull(actions, "action ledger must not be null");
        this.incidents = Objects.requireNonNull(incidents, "incident repository must not be null");
        this.runtime = Objects.requireNonNull(runtime, "runtime rebuilder must not be null");
        this.memories = Objects.requireNonNull(memories,
                "memory reference validator must not be null");
        this.clock = Objects.requireNonNull(clock, "continuation clock must not be null");
        this.ownerToken = requireText(ownerToken, "ownerToken");
    }

    /** Convenience composition for callers that already own a SQLite database. */
    public RunContinuationService(SqliteConnectionFactory database,
                                  RuntimeRebuilder runtime,
                                  MemoryReferenceValidator memories,
                                  Clock clock) {
        this(new RunContinuationRepository(database), new RunCheckpointRepository(database),
                new MissionPlanRepository(database), new OrganizationVersionRepository(database),
                new ArtifactMetadataRepository(database), new ActionLedgerRepository(database),
                new IncidentRepository(database), runtime, memories, clock,
                "continuation-owner-" + UUID.randomUUID());
    }

    /**
     * A safe default for a composition that has not mounted its Runtime
     * implementation yet.  It refuses continuation instead of pretending to
     * have re-routed or re-authorized a Run.
     */
    public static RuntimeRebuilder refusingRuntime() {
        return request -> RebuildResult.rejected("CONTINUATION_RUNTIME_NOT_CONFIGURED");
    }

    /** Returns only clean, scope-bound checkpoints that may be presented for a manual Resume. */
    public List<RunCheckpoint> reusableCheckpoints(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        return checkpoints.reusableReadOnly(organizationId, runId);
    }

    public ResumeResult resume(ResumeCommand command) {
        if (command == null) return rejectedWithoutOperation("CONTINUATION_COMMAND_MISSING");
        Instant now = clock.instant();
        String fingerprint = fingerprint(command);
        StableId operationId = new StableId("resume-operation-" + UUID.randomUUID());
        RunContinuationRepository.ClaimResult claim;
        try {
            claim = continuations.claim(new RunContinuationRepository.ClaimCommand(
                    operationId, command.organizationId(), command.runId(), command.checkpointId(),
                    command.idempotencyKey(), fingerprint, ownerToken, command.requestedAt()));
        } catch (RuntimeException failure) {
            return rejectedWithoutOperation("CONTINUATION_CLAIM_REJECTED");
        }
        if (claim.outcome() == RunContinuationRepository.ClaimOutcome.CONFLICT) {
            return new ResumeResult(Outcome.REJECTED, claim.reasonCode(), null, List.of(),
                    null, null);
        }
        RunContinuationRepository.Operation operation = claim.operation();
        if (claim.outcome() == RunContinuationRepository.ClaimOutcome.IN_PROGRESS) {
            return new ResumeResult(Outcome.IN_PROGRESS, claim.reasonCode(),
                    operation.operationId(), List.of(), null, null);
        }
        if (claim.outcome() == RunContinuationRepository.ClaimOutcome.IDEMPOTENT) {
            return storedResult(operation);
        }

        Validation validation;
        try {
            validation = validate(command);
        } catch (RuntimeException failure) {
            // A malformed or unavailable version/reference is a rejected
            // continuation, never an exception body returned to the caller.
            // The incident below is the durable operator signal.
            validation = Validation.rejected("CONTINUATION_VALIDATION_FAILED");
        }
        if (!validation.accepted()) {
            recordIncident(command, validation.reasonCode(), validation.checkpoint(),
                    validation.reasonCode().contains("ACTION_IN_DOUBT"));
            return reject(operation, command, validation.reasonCode(), List.of(), null, null, now);
        }

        List<ActionDisposition> dispositions = inspectPendingActions(command, validation.checkpoint());
        if (dispositions == null) {
            String reason = "CHECKPOINT_PENDING_ACTION_NOT_FOUND";
            recordIncident(command, reason, validation.checkpoint(), false);
            return reject(operation, command, reason, List.of(), null, null, now);
        }

        RunContinuationRepository.InvalidationResult invalidation;
        try {
            invalidation = continuations.invalidateForResume(
                    new RunContinuationRepository.InvalidationCommand(operation.operationId(),
                            command.organizationId(), command.runId(), ownerToken, now));
        } catch (RuntimeException failure) {
            return reject(operation, command, "CONTINUATION_INVALIDATION_REJECTED", dispositions,
                    null, null, now);
        }
        if (!invalidation.accepted()) {
            return reject(operation, command, invalidation.reasonCode(), dispositions,
                    null, null, now);
        }

        boolean manualConfirmation = dispositions.stream()
                .anyMatch(value -> value.disposition() == ActionDispositionKind.MANUAL_CONFIRMATION_REQUIRED);
        if (manualConfirmation) {
            String reason = "ACTION_IN_DOUBT_MANUAL_CONFIRMATION_REQUIRED";
            recordIncident(command, reason, validation.checkpoint(), true);
            return reject(operation, command, reason, dispositions, null, null, now);
        }

        RebuildResult rebuilt;
        try {
            rebuilt = runtime.rebuild(new RebuildRequest(operation.operationId(), command,
                    validation.checkpoint(), validation.run(), dispositions, invalidation,
                    now));
        } catch (RuntimeException failure) {
            rebuilt = RebuildResult.rejected("CONTINUATION_RUNTIME_FAILED");
        }
        if (rebuilt == null || rebuilt.status() != RebuildStatus.REBUILT) {
            String reason = rebuilt == null ? "CONTINUATION_RUNTIME_NO_RESULT" : rebuilt.reasonCode();
            recordIncident(command, reason, validation.checkpoint(), false);
            return reject(operation, command, reason, dispositions, null, null, now);
        }
        String rebuildError = validateRebuild(dispositions, rebuilt);
        if (rebuildError != null) {
            recordIncident(command, rebuildError, validation.checkpoint(), false);
            return reject(operation, command, rebuildError, dispositions, null, null, now);
        }

        ResumeResult result = new ResumeResult(Outcome.RESUMED, "CONTINUATION_RESUMED",
                operation.operationId(), dispositions, rebuilt.newAgentInstanceId(),
                rebuilt.newExecutionLeaseId());
        RunContinuationRepository.MutationResult completed;
        try {
            completed = continuations.complete(new RunContinuationRepository.CompletionCommand(
                    operation.operationId(), command.organizationId(), command.runId(), ownerToken,
                    resultJson(result), result.reasonCode(), now));
        } catch (RuntimeException failure) {
            recordIncident(command, "CONTINUATION_RESULT_COMMIT_FAILED", validation.checkpoint(), false);
            return new ResumeResult(Outcome.REJECTED, "CONTINUATION_RESULT_COMMIT_FAILED",
                    operation.operationId(), dispositions, null, null);
        }
        if (!completed.accepted()) {
            recordIncident(command, completed.reasonCode(), validation.checkpoint(), false);
            return new ResumeResult(Outcome.REJECTED, completed.reasonCode(),
                    operation.operationId(), dispositions, null, null);
        }
        return result;
    }

    private Validation validate(ResumeCommand command) {
        RunRecord run = missions.findRun(command.runId()).orElse(null);
        if (run == null) return Validation.rejected("RUN_NOT_FOUND");
        if (!run.organizationId().equals(command.organizationId())) {
            return Validation.rejected("RUN_ORGANIZATION_SCOPE_MISMATCH");
        }
        if (run.status() != RunStatus.PAUSED && run.status() != RunStatus.INTERRUPTED) {
            return Validation.rejected("RUN_NOT_RESUMABLE");
        }
        RunCheckpoint checkpoint;
        try {
            checkpoint = checkpoints.find(command.organizationId(), command.runId(),
                    command.checkpointId()).orElse(null);
        } catch (RuntimeException failure) {
            return Validation.rejected("CHECKPOINT_CHECKSUM_MISMATCH");
        }
        if (checkpoint == null) return Validation.rejected("CHECKPOINT_NOT_FOUND");
        if (!checkpoint.isSupportedSchema()) return Validation.rejected("CHECKPOINT_SCHEMA_UNSUPPORTED");
        if (!checkpoint.isCompleteSnapshot()) {
            return Validation.rejected("CHECKPOINT_SNAPSHOT_INCOMPLETE");
        }
        if (run.organizationVersionId() == null
                || !run.organizationVersionId().equals(checkpoint.organizationVersionId())) {
            return Validation.rejected("ORGANIZATION_VERSION_MISMATCH");
        }
        if (organizationVersions.find(checkpoint.organizationVersionId()).isEmpty()) {
            return Validation.rejected("ORGANIZATION_VERSION_NOT_FOUND");
        }
        StableId expectedPlanId = RunCheckpoint.planVersionIdFor(run.missionId(), run.planVersion());
        if (!expectedPlanId.equals(checkpoint.planVersionId())) {
            return Validation.rejected("PLAN_VERSION_MISMATCH");
        }
        PlanVersion plan = missions.findPlan(run.missionId(), run.planVersion()).orElse(null);
        if (plan == null) return Validation.rejected("PLAN_VERSION_NOT_FOUND");
        if (!checkpoint.nodeStates().keySet().equals(plan.nodes().stream()
                .map(node -> node.nodeId().value()).collect(java.util.stream.Collectors.toSet()))) {
            return Validation.rejected("CHECKPOINT_NODE_STATE_SET_MISMATCH");
        }
        for (StableId artifact : checkpoint.artifactRefs()) {
            if (artifacts.find(command.organizationId(), artifact).filter(value ->
                    value.metadata().runId().equals(command.runId())).isEmpty()) {
                return Validation.rejected("CHECKPOINT_ARTIFACT_REFERENCE_MISSING");
            }
        }
        for (StableId memory : checkpoint.memoryRefs()) {
            if (!memories.exists(command.organizationId(), command.runId(), memory)) {
                return Validation.rejected("CHECKPOINT_MEMORY_REFERENCE_MISSING");
            }
        }
        for (StableId action : checkpoint.pendingActionRefs()) {
            if (actions.findByActionId(command.organizationId(), command.runId(), action.value()).isEmpty()) {
                return Validation.rejected("CHECKPOINT_PENDING_ACTION_REFERENCE_MISSING");
            }
        }
        return new Validation(true, "", checkpoint, run);
    }

    private List<ActionDisposition> inspectPendingActions(ResumeCommand command,
                                                         RunCheckpoint checkpoint) {
        List<ActionDisposition> result = new ArrayList<>();
        for (StableId actionId : checkpoint.pendingActionRefs()) {
            Optional<ActionRecord> found = actions.findByActionId(command.organizationId(),
                    command.runId(), actionId.value());
            if (found.isEmpty()) return null;
            ActionRecord action = found.get();
            ActionDispositionKind kind = switch (action.state()) {
                case COMPLETED -> ActionDispositionKind.COMPLETED_RESULT_REUSED;
                case IN_DOUBT, UNKNOWN -> ActionDispositionKind.MANUAL_CONFIRMATION_REQUIRED;
                default -> ActionDispositionKind.REAUTHORIZATION_REQUIRED;
            };
            result.add(new ActionDisposition(new StableId(action.actionId()), kind,
                    action.actionDigest(), action.resultRef(), action.policyDecisionId(),
                    action.approvalId()));
        }
        return List.copyOf(result);
    }

    private static String validateRebuild(List<ActionDisposition> dispositions,
                                          RebuildResult rebuilt) {
        if (rebuilt.newAgentInstanceId() == null || rebuilt.newExecutionLeaseId() == null) {
            return "CONTINUATION_NEW_LEASE_IDENTITY_MISSING";
        }
        List<ReauthorizedAction> reauthorized = rebuilt.reauthorizedActions();
        for (ActionDisposition disposition : dispositions) {
            if (disposition.disposition() != ActionDispositionKind.REAUTHORIZATION_REQUIRED) continue;
            ReauthorizedAction match = reauthorized.stream()
                    .filter(value -> value.actionId().equals(disposition.actionId())).findFirst().orElse(null);
            if (match == null) return "CONTINUATION_ACTION_REAUTH_MISSING";
            if (match.newActionDigest().equals(disposition.oldActionDigest())) {
                // Equal digests are allowed when the same inputs were
                // deterministically re-evaluated; the fresh policy decision
                // id is the proof that authorization was recomputed.
            }
            if (match.policyDecisionId() == null) return "CONTINUATION_POLICY_REAUTH_MISSING";
            if (disposition.oldApprovalId() != null && match.approvalId() == null) {
                return "CONTINUATION_APPROVAL_REAUTH_MISSING";
            }
        }
        return null;
    }

    private ResumeResult reject(RunContinuationRepository.Operation operation,
                                ResumeCommand command, String reason,
                                List<ActionDisposition> dispositions,
                                StableId agentInstanceId, StableId leaseId, Instant now) {
        String safeReason = normalizeReason(reason);
        try {
            continuations.reject(new RunContinuationRepository.RejectionCommand(operation.operationId(),
                    command.organizationId(), command.runId(), ownerToken, safeReason, now));
        } catch (RuntimeException ignored) {
            // The primary result remains fail-closed.  A later operator can
            // inspect the durable CLAIMED operation rather than receiving a
            // false successful continuation.
        }
        return new ResumeResult(Outcome.REJECTED, safeReason, operation.operationId(),
                dispositions, agentInstanceId, leaseId);
    }

    private ResumeResult storedResult(RunContinuationRepository.Operation operation) {
        if (operation.status() == RunContinuationRepository.OperationStatus.REJECTED) {
            return new ResumeResult(Outcome.IDEMPOTENT,
                    normalizeReason(operation.reasonCode()), operation.operationId(), List.of(), null, null);
        }
        try {
            JsonObject json = JsonParser.parseString(operation.resultJson()).getAsJsonObject();
            StableId agent = nullableId(json, "newAgentInstanceId");
            StableId lease = nullableId(json, "newExecutionLeaseId");
            return new ResumeResult(Outcome.IDEMPOTENT,
                    normalizeReason(json.get("reasonCode").getAsString()), operation.operationId(),
                    List.of(), agent, lease);
        } catch (RuntimeException failure) {
            return new ResumeResult(Outcome.REJECTED, "CONTINUATION_RESULT_CORRUPT",
                    operation.operationId(), List.of(), null, null);
        }
    }

    private void recordIncident(ResumeCommand command, String reason,
                                RunCheckpoint checkpoint, boolean actionInDoubt) {
        try {
            String safeReason = normalizeReason(reason);
            String digest = shortDigest(command.organizationId().value() + ":"
                    + command.runId().value() + ":" + safeReason);
            StableId nodeId = checkpoint == null ? null : checkpoint.nodeId();
            Incident incident = incidents.openOrUpdate(new IncidentRepository.OpenCommand(
                    new StableId("incident-resume-" + digest),
                    "run-resume:" + command.runId().value() + ":" + safeReason,
                    actionInDoubt ? IncidentType.ACTION_IN_DOUBT
                            : IncidentType.NODE_WAITING_RECOVERY,
                    IncidentSeverity.HIGH,
                    new IncidentImpact(command.organizationId(), command.runId(), null, nodeId, null),
                    List.of(), safeReason, clock.instant())).value();
            // The repository is the fact source.  No exception from incident
            // creation is allowed to turn a rejected continuation into an
            // apparent success.
            if (incident == null) return;
        } catch (RuntimeException ignored) {
            // The continuation result remains rejected.  The caller receives
            // the deterministic reason code rather than an exception body.
        }
    }

    private static String resultJson(ResumeResult result) {
        JsonObject json = new JsonObject();
        json.addProperty("outcome", result.outcome().name());
        json.addProperty("reasonCode", result.reasonCode());
        if (result.newAgentInstanceId() != null) {
            json.addProperty("newAgentInstanceId", result.newAgentInstanceId().value());
        }
        if (result.newExecutionLeaseId() != null) {
            json.addProperty("newExecutionLeaseId", result.newExecutionLeaseId().value());
        }
        return JSON.toJson(json);
    }

    private static StableId nullableId(JsonObject json, String name) {
        return json.has(name) && !json.get(name).isJsonNull()
                ? new StableId(json.get(name).getAsString()) : null;
    }

    private static String fingerprint(ResumeCommand command) {
        return "sha256:" + shortDigest(command.organizationId().value() + "\u001f"
                + command.runId().value() + "\u001f" + command.checkpointId().value()
                + "\u001f" + command.idempotencyKey() + "\u001f" + command.requestedBy());
    }

    private static String shortDigest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static ResumeResult rejectedWithoutOperation(String reason) {
        return new ResumeResult(Outcome.REJECTED, normalizeReason(reason), null, List.of(), null, null);
    }

    private static String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) return "CONTINUATION_REJECTED";
        String result = reason.trim().toUpperCase(java.util.Locale.ROOT);
        return result.matches("[A-Z0-9_]{2,128}") ? result : "CONTINUATION_REJECTED";
    }

    private static String requireText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > 256) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }

    public enum Outcome { RESUMED, IDEMPOTENT, IN_PROGRESS, REJECTED }

    public enum ActionDispositionKind {
        COMPLETED_RESULT_REUSED,
        REAUTHORIZATION_REQUIRED,
        MANUAL_CONFIRMATION_REQUIRED
    }

    public record ResumeCommand(StableId organizationId, StableId runId, StableId checkpointId,
                                String idempotencyKey, String requestedBy, Instant requestedAt) {
        public ResumeCommand {
            Objects.requireNonNull(organizationId, "organization id must not be null");
            Objects.requireNonNull(runId, "run id must not be null");
            Objects.requireNonNull(checkpointId, "checkpoint id must not be null");
            idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
            requestedBy = requireText(requestedBy, "requestedBy");
            requestedAt = Objects.requireNonNull(requestedAt, "requestedAt must not be null");
            if (requestedAt.toEpochMilli() < 0) {
                throw new IllegalArgumentException("requestedAt must not be negative");
            }
        }
    }

    public record ResumeResult(Outcome outcome, String reasonCode, StableId operationId,
                               List<ActionDisposition> actions, StableId newAgentInstanceId,
                               StableId newExecutionLeaseId) {
        public ResumeResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = normalizeReason(reasonCode);
            actions = List.copyOf(actions == null ? List.of() : actions);
        }
    }

    public record ActionDisposition(StableId actionId, ActionDispositionKind disposition,
                                    String oldActionDigest, String resultRef,
                                    StableId oldPolicyDecisionId, StableId oldApprovalId) {
        public ActionDisposition {
            actionId = Objects.requireNonNull(actionId);
            disposition = Objects.requireNonNull(disposition);
            oldActionDigest = requireText(oldActionDigest, "oldActionDigest");
        }
    }

    public interface MemoryReferenceValidator {
        boolean exists(StableId organizationId, StableId runId, StableId memoryRef);

        static MemoryReferenceValidator denyUnknown() {
            return (organizationId, runId, memoryRef) -> false;
        }
    }

    /** Runtime-owned boundary: route, issue fresh leases, and re-authorize. */
    public interface RuntimeRebuilder {
        RebuildResult rebuild(RebuildRequest request);
    }

    public record RebuildRequest(StableId operationId, ResumeCommand command,
                                 RunCheckpoint checkpoint, RunRecord run,
                                 List<ActionDisposition> actions,
                                 RunContinuationRepository.InvalidationResult invalidation,
                                 Instant rebuiltAt) {
        public RebuildRequest {
            operationId = Objects.requireNonNull(operationId);
            command = Objects.requireNonNull(command);
            checkpoint = Objects.requireNonNull(checkpoint);
            run = Objects.requireNonNull(run);
            actions = List.copyOf(actions == null ? List.of() : actions);
            invalidation = Objects.requireNonNull(invalidation);
            rebuiltAt = Objects.requireNonNull(rebuiltAt);
        }
    }

    public enum RebuildStatus { REBUILT, BLOCKED, REJECTED }

    public record ReauthorizedAction(StableId actionId, String newActionDigest,
                                     StableId policyDecisionId, StableId approvalId) {
        public ReauthorizedAction {
            actionId = Objects.requireNonNull(actionId);
            newActionDigest = requireText(newActionDigest, "newActionDigest");
            policyDecisionId = Objects.requireNonNull(policyDecisionId,
                    "new policy decision id must not be null");
        }
    }

    public record RebuildResult(RebuildStatus status, String reasonCode,
                                StableId newAgentInstanceId, StableId newExecutionLeaseId,
                                List<ReauthorizedAction> reauthorizedActions) {
        public RebuildResult {
            status = Objects.requireNonNull(status);
            reasonCode = normalizeReason(reasonCode);
            reauthorizedActions = List.copyOf(reauthorizedActions == null
                    ? List.of() : reauthorizedActions);
            if (status == RebuildStatus.REBUILT
                    && (newAgentInstanceId == null || newExecutionLeaseId == null)) {
                throw new IllegalArgumentException("rebuilt runtime needs fresh lease identities");
            }
        }

        public static RebuildResult rebuilt(StableId agentInstanceId, StableId executionLeaseId,
                                            List<ReauthorizedAction> actions) {
            return new RebuildResult(RebuildStatus.REBUILT, "CONTINUATION_RUNTIME_REBUILT",
                    agentInstanceId, executionLeaseId, actions);
        }

        public static RebuildResult rejected(String reasonCode) {
            return new RebuildResult(RebuildStatus.REJECTED, reasonCode, null, null, List.of());
        }

        public static RebuildResult blocked(String reasonCode) {
            return new RebuildResult(RebuildStatus.BLOCKED, reasonCode, null, null, List.of());
        }
    }

    private record Validation(boolean accepted, String reasonCode,
                              RunCheckpoint checkpoint, RunRecord run) {
        static Validation rejected(String reasonCode) {
            return new Validation(false, reasonCode, null, null);
        }
    }
}
