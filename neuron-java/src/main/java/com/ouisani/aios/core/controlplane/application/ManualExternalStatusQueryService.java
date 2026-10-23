package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Performs exactly one caller-requested external status observation for a
 * durable dispatch.  The service is deliberately read-only with respect to
 * the control plane and has no retry loop or scheduler.
 */
public final class ManualExternalStatusQueryService {

    private final RunResumeAdapterDispatchRepository dispatches;
    private final RunResumeLeaseInvalidationRepository invalidations;
    private final RunExternalStatusPort statusPort;
    private final Clock clock;

    public ManualExternalStatusQueryService(SqliteConnectionFactory database,
                                             RunExternalStatusPort statusPort,
                                             Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.dispatches = new RunResumeAdapterDispatchRepository(database);
        this.invalidations = new RunResumeLeaseInvalidationRepository(database);
        this.statusPort = Objects.requireNonNull(statusPort, "status port must not be null");
        this.clock = Objects.requireNonNull(clock, "status query clock must not be null");
    }

    /** Calls the port once; UNKNOWN and port failures remain non-terminal. */
    public QueryResult query(QueryCommand command) {
        if (command == null) return rejected(null, "EXTERNAL_STATUS_COMMAND_MISSING");
        RunResumeAdapterDispatchFact dispatch = dispatches.find(
                command.organizationId(), command.runId(), command.dispatchId()).orElse(null);
        if (dispatch == null) return rejected(command, "RESUME_ADAPTER_DISPATCH_NOT_FOUND");
        if (!dispatch.resumeLeaseId().equals(command.resumeLeaseId())
                || !dispatch.executorId().equals(command.executorId())
                || !dispatch.idempotencyKey().equals(command.idempotencyKey())) {
            return rejected(command, "EXTERNAL_STATUS_SCOPE_MISMATCH");
        }
        // A process-boundary invalidation is already authoritative.  Do not
        // ask an external system to inspect an identity which cannot resume.
        if (invalidations.find(command.organizationId(), command.runId(),
                command.resumeLeaseId()).isPresent()) {
            return rejected(command, "RESUME_LEASE_INVALIDATED_AFTER_RESTART");
        }
        RunExternalStatusPort.StatusResult observed;
        try {
            observed = statusPort.query(new RunExternalStatusPort.StatusQuery(
                    command.organizationId(), command.runId(), command.dispatchId(),
                    command.resumeLeaseId(), command.executorId(), command.idempotencyKey(),
                    clock.instant()));
        } catch (RuntimeException failure) {
            return uncertain(command, "EXTERNAL_STATUS_QUERY_FAILED");
        }
        if (observed == null) return uncertain(command, "EXTERNAL_STATUS_EMPTY");
        if (!matches(observed, command)) return rejected(command, "EXTERNAL_STATUS_SCOPE_MISMATCH");
        if (observed.status() == RunExternalStatusPort.Status.REJECTED) {
            return rejected(command, observed.errorCode());
        }
        return new QueryResult(Outcome.OBSERVED, command.organizationId(), command.runId(),
                command.dispatchId(), observed.status(), observed.observedAt(), observed.errorCode(),
                observed.status() == RunExternalStatusPort.Status.UNKNOWN);
    }

    private static boolean matches(RunExternalStatusPort.StatusResult observed,
                                   QueryCommand command) {
        return observed.organizationId().equals(command.organizationId())
                && observed.runId().equals(command.runId())
                && observed.dispatchId().equals(command.dispatchId())
                && observed.resumeLeaseId().equals(command.resumeLeaseId())
                && observed.executorId().equals(command.executorId());
    }

    private static QueryResult uncertain(QueryCommand command, String code) {
        return new QueryResult(Outcome.UNCERTAIN, command.organizationId(), command.runId(),
                command.dispatchId(), RunExternalStatusPort.Status.UNKNOWN, Instant.EPOCH, code, true);
    }

    private static QueryResult rejected(QueryCommand command, String code) {
        return new QueryResult(Outcome.REJECTED,
                command == null ? null : command.organizationId(),
                command == null ? null : command.runId(),
                command == null ? null : command.dispatchId(),
                RunExternalStatusPort.Status.REJECTED, Instant.EPOCH,
                code == null || code.isBlank() ? "EXTERNAL_STATUS_REJECTED" : code, true);
    }

    public enum Outcome {
        OBSERVED,
        UNCERTAIN,
        REJECTED
    }

    public record QueryResult(Outcome outcome, StableId organizationId, StableId runId,
                              StableId dispatchId, RunExternalStatusPort.Status status,
                              Instant observedAt, String errorCode,
                              boolean requiresManualResolution) {
        public QueryResult {
            outcome = Objects.requireNonNull(outcome);
            status = Objects.requireNonNull(status);
            observedAt = Objects.requireNonNull(observedAt);
            if (errorCode != null && !isValidText(errorCode, 128)) {
                throw new IllegalArgumentException("errorCode is invalid");
            }
            if (outcome != Outcome.OBSERVED && errorCode == null) {
                throw new IllegalArgumentException("non-observed result needs an error code");
            }
            if (outcome == Outcome.OBSERVED && status == RunExternalStatusPort.Status.REJECTED) {
                throw new IllegalArgumentException("observed result cannot be rejected");
            }
            if (outcome == Outcome.UNCERTAIN && status != RunExternalStatusPort.Status.UNKNOWN) {
                throw new IllegalArgumentException("uncertain result must be UNKNOWN");
            }
            if (status == RunExternalStatusPort.Status.UNKNOWN && !requiresManualResolution) {
                throw new IllegalArgumentException("unknown result requires manual resolution");
            }
        }

        private static boolean isValidText(String value, int maxLength) {
            return !value.isBlank() && value.equals(value.trim()) && value.length() <= maxLength;
        }
    }

    public record QueryCommand(StableId organizationId, StableId runId, StableId dispatchId,
                               StableId resumeLeaseId, StableId executorId,
                               String idempotencyKey) {
        public QueryCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            dispatchId = Objects.requireNonNull(dispatchId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            executorId = Objects.requireNonNull(executorId);
            if (idempotencyKey == null || idempotencyKey.isBlank()
                    || !idempotencyKey.equals(idempotencyKey.trim()) || idempotencyKey.length() > 256) {
                throw new IllegalArgumentException("idempotencyKey is invalid");
            }
        }
    }
}
