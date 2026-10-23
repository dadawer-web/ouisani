package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.adapter.AgentAdapter;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Explicit bridge from a consumed, read-only Resume lease to one Adapter
 * {@code resume} call.  It is a manual continuation boundary, not a recovery
 * worker: it never discovers Runs, starts a thread, or retries in the
 * background.
 */
public final class RunResumeAdapterBridge {

    private final RunResumeLeaseRepository leases;
    private final RunResumeLeaseInvalidationRepository invalidations;
    private final RunCheckpointRepository checkpoints;
    private final RunResumeRuntimeCallbackBoundary admission;
    private final RunResumeResultRepository resultFacts;
    private final RunResumeResultService results;
    private final RunResumeAdapterDispatchResolutionRepository resolutions;
    private final RunResumeAdapterDispatchService dispatchService;
    private final Function<StableId, Optional<AgentAdapter>> adapters;
    private final Clock clock;

    public RunResumeAdapterBridge(SqliteConnectionFactory database,
                                  RunResumeRuntimeCallbackBoundary admission,
                                  RunResumeResultService results,
                                  Function<StableId, Optional<AgentAdapter>> adapters,
                                  Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.leases = new RunResumeLeaseRepository(database);
        this.invalidations = new RunResumeLeaseInvalidationRepository(database);
        this.checkpoints = new RunCheckpointRepository(database);
        this.admission = Objects.requireNonNull(admission,
                "resume runtime admission must not be null");
        this.resultFacts = new RunResumeResultRepository(database);
        this.results = Objects.requireNonNull(results, "resume result service must not be null");
        this.resolutions = new RunResumeAdapterDispatchResolutionRepository(database);
        this.dispatchService = new RunResumeAdapterDispatchService(database, results.journal(), clock);
        this.adapters = Objects.requireNonNull(adapters, "adapter resolver must not be null");
        this.clock = Objects.requireNonNull(clock, "resume bridge clock must not be null");
    }

    /** Executes one explicitly requested, read-only Resume call. */
    public BridgeResult resume(BridgeCommand command) {
        if (command == null || command.consumption() == null) {
            return rejected(null, "RESUME_ADAPTER_COMMAND_MISSING");
        }
        RunResumeLeaseConsumptionService.ConsumeCommand consumption = command.consumption();
        RunResumeLease lease = leases.find(consumption.organizationId(), consumption.runId(),
                consumption.resumeLeaseId()).orElse(null);
        if (lease == null) return rejected(consumption, "RESUME_ADAPTER_LEASE_NOT_FOUND");
        if (invalidations.find(consumption.organizationId(), consumption.runId(),
                consumption.resumeLeaseId()).isPresent()) {
            return rejected(consumption, "RESUME_ADAPTER_LEASE_INVALIDATED_AFTER_RESTART");
        }
        StableId resultId = new StableId("resume-adapter-result-"
                + consumption.resumeLeaseId().value());
        Optional<RunResumeResultFact> existing = resultFacts.find(consumption.organizationId(),
                consumption.runId(), resultId);
        if (existing.isPresent()) {
            if (!existingMatches(existing.get(), consumption)) {
                return rejected(consumption, "RESUME_ADAPTER_RESULT_CONFLICT");
            }
            // A result may have committed just before a process crashed while
            // acknowledging the dispatch.  Repair that control fact without
            // calling the Adapter a second time.
            RunResumeAdapterDispatchService.AcknowledgeResult repaired =
                    dispatchService.acknowledgeExisting(existing.get());
            if (repaired.outcome() == RunResumeAdapterDispatchService.Outcome.REJECTED
                    && !"RESUME_ADAPTER_DISPATCH_NOT_FOUND".equals(repaired.reasonCode())) {
                return rejected(consumption, repaired.reasonCode());
            }
            return new BridgeResult(Outcome.IDEMPOTENT, consumption.organizationId(),
                    consumption.runId(), consumption.resumeLeaseId(), resultId,
                    AgentAdapter.OperationStatus.ALREADY_DONE, existing.get(), null);
        }

        AgentAdapter adapter;
        try {
            adapter = adapters.apply(lease.agentInstance().executorId()).orElse(null);
        } catch (RuntimeException failure) {
            return rejected(consumption, "RESUME_ADAPTER_RESOLVER_FAILED");
        }
        if (adapter == null) return rejected(consumption, "RESUME_ADAPTER_NOT_MOUNTED");
        AgentAdapter.AdapterDescription description = adapter.describe();
        if (!supportsReadOnlyResume(description)) {
            return rejected(consumption, "RESUME_ADAPTER_READ_ONLY_UNPROVEN");
        }

        RunResumeRuntimeCallbackBoundary.Result admitted = admission.acceptReadOnly(
                new RunResumeRuntimeCallbackBoundary.ReadOnlyCallbackRequest(consumption));
        if (admitted.outcome() == RunResumeRuntimeCallbackBoundary.RuntimeOutcome.REJECTED) {
            return rejected(consumption, admitted.reasonCode());
        }
        RunCheckpoint checkpoint = checkpoints.find(consumption.organizationId(),
                consumption.runId(), lease.checkpointId()).orElse(null);
        if (checkpoint == null) return rejected(consumption, "RESUME_ADAPTER_CHECKPOINT_NOT_FOUND");

        RunResumeAdapterDispatchFact dispatch;
        try {
            RunResumeLeaseConsumption persistedConsumption = leases.findConsumption(
                    consumption.organizationId(), consumption.runId(),
                    consumption.resumeLeaseId()).orElse(null);
            if (persistedConsumption == null) {
                return rejected(consumption, "RESUME_ADAPTER_CONSUMPTION_NOT_FOUND");
            }
            dispatch = RunResumeAdapterDispatchFact.issue(
                    new StableId("resume-adapter-dispatch-" + consumption.resumeLeaseId().value()),
                    resultId, lease, persistedConsumption,
                    description, clock.instant());
        } catch (RuntimeException failure) {
            return rejected(consumption, "RESUME_ADAPTER_DISPATCH_INVALID");
        }
        if (resolutions.findByDispatch(consumption.organizationId(), consumption.runId(),
                dispatch.dispatchId()).isPresent()) {
            return rejected(consumption, "RESUME_ADAPTER_DISPATCH_IN_DOUBT");
        }
        RunResumeAdapterDispatchService.ReserveResult reservation;
        try {
            reservation = dispatchService.reserve(dispatch);
        } catch (RuntimeException failure) {
            return rejected(consumption, "RESUME_ADAPTER_DISPATCH_STORAGE_UNAVAILABLE");
        }
        if (reservation.outcome() == RunResumeAdapterDispatchService.Outcome.REJECTED) {
            return rejected(consumption, reservation.reasonCode());
        }
        if (reservation.outcome() == RunResumeAdapterDispatchService.Outcome.IDEMPOTENT) {
            if (reservation.dispatch().status() == RunResumeAdapterDispatchFact.Status.ACKNOWLEDGED) {
                return rejected(consumption, "RESUME_ADAPTER_ACK_WITHOUT_RESULT");
            }
            // Another caller owns the durable reservation.  Fail closed; an
            // explicit reconciliation command may later use the same key.
            return rejected(consumption, "RESUME_ADAPTER_DISPATCH_IN_FLIGHT");
        }
        AgentAdapter.OperationResult operation;
        try {
            operation = adapter.resume(new AgentAdapter.ResumeRequest(
                    new StableId(consumption.idempotencyKey()), consumption.runId(), lease.checkpointId(),
                    consumption.requestedAt()));
        } catch (RuntimeException failure) {
            operation = new AgentAdapter.OperationResult(AgentAdapter.OperationStatus.REJECTED,
                    consumption.runId(), lease.checkpointId(),
                    new AgentAdapter.StructuredError("RESUME_ADAPTER_CALL_FAILED",
                            "read-only resume adapter call failed", false, java.util.Map.of()));
        }
        if (operation == null || !consumption.runId().equals(operation.runId())) {
            operation = new AgentAdapter.OperationResult(AgentAdapter.OperationStatus.REJECTED,
                    consumption.runId(), lease.checkpointId(),
                    new AgentAdapter.StructuredError("RESUME_ADAPTER_RESPONSE_INVALID",
                            "read-only resume adapter response was invalid", false,
                            java.util.Map.of()));
        }

        RunResumeResultFact.ResultStatus resultStatus = operation.successful()
                ? RunResumeResultFact.ResultStatus.SUCCEEDED
                : RunResumeResultFact.ResultStatus.FAILED;
        String summary = operation.successful()
                ? "read-only resume adapter call accepted"
                : "read-only resume adapter call rejected: "
                + (operation.error() == null ? "ADAPTER_REJECTED" : operation.error().code());
        RunResumeResultService.RecordCommand resultCommand = new RunResumeResultService.RecordCommand(
                resultId, consumption.organizationId(), consumption.runId(),
                consumption.resumeLeaseId(), consumption.authorizationId(), lease.checkpointId(),
                lease.nodeId(), checkpoint.actionId(), consumption.agentInstanceId(),
                consumption.assignmentLeaseId(), consumption.actionDigest(), resultStatus, summary,
                List.of(), clock.instant(), "resume-adapter-bridge");
        RunResumeResultService.RecordResult recorded;
        try {
            recorded = results.record(resultCommand);
        } catch (RuntimeException failure) {
            // The durable dispatch remains pending.  Do not hide the storage
            // failure or issue a second external call from this method.
            return rejected(consumption, "RESUME_ADAPTER_RESULT_STORAGE_UNAVAILABLE");
        }
        if (recorded.outcome() == RunResumeResultService.Outcome.REJECTED) {
            return rejected(consumption, recorded.reasonCode());
        }
        return new BridgeResult(recorded.outcome() == RunResumeResultService.Outcome.IDEMPOTENT
                ? Outcome.IDEMPOTENT : Outcome.RECORDED, consumption.organizationId(),
                consumption.runId(), consumption.resumeLeaseId(), resultId, operation.status(),
                recorded.result(), null);
    }

    private static boolean supportsReadOnlyResume(AgentAdapter.AdapterDescription description) {
        if (description == null
                || !description.flags().contains(AgentAdapter.CapabilityFlag.RESUME)
                || !description.flags().contains(AgentAdapter.CapabilityFlag.READ_ONLY_RESUME)) {
            return false;
        }
        return description.capabilities().stream()
                .anyMatch(capability -> capability.operations().contains("resume.read_only"));
    }

    private static boolean existingMatches(RunResumeResultFact result,
                                           RunResumeLeaseConsumptionService.ConsumeCommand command) {
        return result.resumeLeaseId().equals(command.resumeLeaseId())
                && result.authorizationId().equals(command.authorizationId())
                && result.organizationId().equals(command.organizationId())
                && result.runId().equals(command.runId())
                && result.agentInstanceId().equals(command.agentInstanceId())
                && result.assignmentLeaseId().equals(command.assignmentLeaseId())
                && result.actionDigest().equals(command.actionDigest());
    }

    private static BridgeResult rejected(
            RunResumeLeaseConsumptionService.ConsumeCommand command, String reasonCode) {
        return new BridgeResult(Outcome.REJECTED,
                command == null ? null : command.organizationId(),
                command == null ? null : command.runId(),
                command == null ? null : command.resumeLeaseId(), null, null, null,
                reasonCode == null || reasonCode.isBlank()
                        ? "RESUME_ADAPTER_REJECTED" : reasonCode);
    }

    public enum Outcome {
        RECORDED,
        IDEMPOTENT,
        REJECTED
    }

    public record BridgeResult(Outcome outcome, StableId organizationId, StableId runId,
                               StableId resumeLeaseId, StableId resultId,
                               AgentAdapter.OperationStatus adapterStatus,
                               RunResumeResultFact result, String reasonCode) {
        public BridgeResult {
            outcome = Objects.requireNonNull(outcome);
            if (outcome == Outcome.RECORDED || outcome == Outcome.IDEMPOTENT) {
                Objects.requireNonNull(result);
                Objects.requireNonNull(resultId);
            }
            if (outcome == Outcome.REJECTED) reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record BridgeCommand(
            RunResumeLeaseConsumptionService.ConsumeCommand consumption) {
    }
}
