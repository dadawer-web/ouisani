package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.util.Objects;

/**
 * Runtime-side admission boundary for an explicitly re-authorized read-only
 * continuation.
 *
 * <p>The boundary consumes the fresh Resume lease before a Runtime may act on
 * the callback.  It also re-reads the authorization and checkpoint so a
 * caller cannot turn a validly shaped lease into a side-effect continuation.
 * This class deliberately has no Adapter, Tool or WorkflowEngine dependency;
 * an accepted result is permission to enter a future read-only continuation
 * path, not an instruction to execute one.</p>
 */
public final class RunResumeRuntimeCallbackBoundary {

    private final RunResumeLeaseRepository leases;
    private final RunResumeAuthorizationRepository authorizations;
    private final RunCheckpointRepository checkpoints;
    private final RunResumeLeaseConsumptionService consumption;
    private final RunResumeLeaseInvalidationRepository invalidations;

    public RunResumeRuntimeCallbackBoundary(SqliteConnectionFactory database,
                                            RunResumeLeaseConsumptionService consumption) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.consumption = Objects.requireNonNull(consumption,
                "resume lease consumption service must not be null");
        this.leases = new RunResumeLeaseRepository(database);
        this.authorizations = new RunResumeAuthorizationRepository(database);
        this.checkpoints = new RunCheckpointRepository(database);
        this.invalidations = new RunResumeLeaseInvalidationRepository(database);
    }

    /**
     * Atomically admits one read-only callback and consumes its fresh Lease.
     * Repeating the exact request is idempotent; no other request can reuse
     * the consumed Lease.
     */
    public Result acceptReadOnly(ReadOnlyCallbackRequest request) {
        if (request == null || request.consumption() == null) {
            return rejected(null, "RESUME_RUNTIME_CALLBACK_MISSING");
        }
        RunResumeLeaseConsumptionService.ConsumeCommand command = request.consumption();
        RunResumeLease lease = leases.find(command.organizationId(), command.runId(),
                command.resumeLeaseId()).orElse(null);
        if (lease == null) return rejected(command, "RESUME_RUNTIME_LEASE_NOT_FOUND");
        if (invalidations.find(command.organizationId(), command.runId(),
                command.resumeLeaseId()).isPresent()) {
            return rejected(command, "RESUME_RUNTIME_LEASE_INVALIDATED_AFTER_RESTART");
        }

        RunResumeAuthorization authorization = authorizations.find(command.organizationId(),
                command.runId(), command.authorizationId()).orElse(null);
        if (authorization == null) {
            return rejected(command, "RESUME_RUNTIME_AUTHORIZATION_NOT_FOUND");
        }
        if (!authorization.activeAt(command.requestedAt())) {
            return rejected(command, "RESUME_RUNTIME_AUTHORIZATION_EXPIRED");
        }
        if (authorization.replayability() != RunCheckpoint.Replayability.READ_ONLY_REUSABLE) {
            return rejected(command, "RESUME_RUNTIME_SIDE_EFFECT_NOT_REPLAYABLE");
        }
        if (!lease.authorizationId().equals(authorization.authorizationId())
                || !lease.checkpointId().equals(authorization.checkpointId())
                || !lease.actionDigest().equals(authorization.actionDigest())) {
            return rejected(command, "RESUME_RUNTIME_AUTHORIZATION_BINDING_MISMATCH");
        }

        RunCheckpoint checkpoint = checkpoints.find(command.organizationId(), command.runId(),
                lease.checkpointId()).orElse(null);
        if (checkpoint == null) return rejected(command, "RESUME_RUNTIME_CHECKPOINT_NOT_FOUND");
        if (!checkpoint.mayReuseReadOnlyResult()) {
            return rejected(command, "RESUME_RUNTIME_SIDE_EFFECT_NOT_REPLAYABLE");
        }
        if (!Objects.equals(checkpoint.actionDigest(), lease.actionDigest())) {
            return rejected(command, "RESUME_RUNTIME_CHECKPOINT_DIGEST_MISMATCH");
        }

        RunResumeLeaseConsumptionService.ConsumeResult result = consumption.consume(command);
        return switch (result.outcome()) {
            case CONSUMED -> accepted(command, RuntimeOutcome.ACCEPTED,
                    "RESUME_READ_ONLY_CALLBACK_ACCEPTED");
            case IDEMPOTENT -> accepted(command, RuntimeOutcome.IDEMPOTENT,
                    "RESUME_READ_ONLY_CALLBACK_IDEMPOTENT");
            case REJECTED -> rejected(command, result.reasonCode());
        };
    }

    private static Result accepted(RunResumeLeaseConsumptionService.ConsumeCommand command,
                                   RuntimeOutcome outcome, String reasonCode) {
        return new Result(outcome, command.organizationId(), command.runId(),
                command.resumeLeaseId(), command.agentInstanceId(), command.actionDigest(),
                true, reasonCode);
    }

    private static Result rejected(RunResumeLeaseConsumptionService.ConsumeCommand command,
                                   String reasonCode) {
        return new Result(RuntimeOutcome.REJECTED,
                command == null ? null : command.organizationId(),
                command == null ? null : command.runId(),
                command == null ? null : command.resumeLeaseId(),
                command == null ? null : command.agentInstanceId(),
                command == null ? null : command.actionDigest(), true,
                reasonCode == null || reasonCode.isBlank()
                        ? "RESUME_RUNTIME_CALLBACK_REJECTED" : reasonCode);
    }

    public enum RuntimeOutcome { ACCEPTED, IDEMPOTENT, REJECTED }

    public record ReadOnlyCallbackRequest(
            RunResumeLeaseConsumptionService.ConsumeCommand consumption) {
    }

    public record Result(
            RuntimeOutcome outcome,
            StableId organizationId,
            StableId runId,
            StableId resumeLeaseId,
            StableId agentInstanceId,
            String actionDigest,
            boolean readOnly,
            String reasonCode) {
        public Result {
            outcome = Objects.requireNonNull(outcome, "runtime callback outcome must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "runtime callback reason must not be null");
        }
    }
}
