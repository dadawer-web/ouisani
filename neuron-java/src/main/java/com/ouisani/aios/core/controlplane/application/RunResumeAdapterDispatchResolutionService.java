package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Explicit, operator-driven handling for a dispatch whose external outcome is unknown. */
public final class RunResumeAdapterDispatchResolutionService {

    private final RunControlJournal journal;
    private final RunResumeAdapterDispatchRepository dispatches;
    private final RunResumeAdapterDispatchResolutionRepository resolutions;
    private final Clock clock;

    public RunResumeAdapterDispatchResolutionService(SqliteConnectionFactory database,
                                                     RunControlJournal journal,
                                                     Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.dispatches = new RunResumeAdapterDispatchRepository(database);
        this.resolutions = new RunResumeAdapterDispatchResolutionRepository(database);
        this.clock = Objects.requireNonNull(clock, "dispatch resolution clock must not be null");
    }

    public ResolutionResult markInDoubt(MarkCommand command) {
        if (command == null) return rejected("RESUME_ADAPTER_RESOLUTION_COMMAND_MISSING");
        Optional<RunResumeAdapterDispatchResolutionFact> existing = resolutions.findByDispatch(
                command.organizationId(), command.runId(), command.dispatchId());
        if (existing.isPresent()) {
            return matches(existing.get(), command)
                    ? new ResolutionResult(Outcome.IDEMPOTENT, existing.get(), null)
                    : rejected("RESUME_ADAPTER_RESOLUTION_CONFLICT");
        }
        RunResumeAdapterDispatchFact dispatch = dispatches.findByLease(
                command.organizationId(), command.runId(), command.resumeLeaseId()).orElse(null);
        if (dispatch == null || !dispatch.dispatchId().equals(command.dispatchId())
                || !dispatch.resultId().equals(command.resultId())) {
            return rejected("RESUME_ADAPTER_DISPATCH_NOT_FOUND");
        }
        if (dispatch.status() != RunResumeAdapterDispatchFact.Status.DISPATCHED) {
            return rejected("RESUME_ADAPTER_DISPATCH_ALREADY_ACKNOWLEDGED");
        }
        Instant now = clock.instant();
        RunResumeAdapterDispatchResolutionFact resolution;
        try {
            resolution = RunResumeAdapterDispatchResolutionFact.markInDoubt(
                    new StableId("resume-adapter-resolution-" + dispatch.dispatchId().value()),
                    dispatch, command.reason(), command.resolvedBy(), now);
        } catch (RuntimeException failure) {
            return rejected("RESUME_ADAPTER_RESOLUTION_INVALID");
        }
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("resume-adapter-resolution-event-" + resolution.resolutionId().value()),
                ControlPlaneEvent.Type.RUN_RESUME_ADAPTER_DISPATCH_IN_DOUBT,
                journal.nextSequence(resolution.organizationId(), resolution.runId()), now,
                "resume-adapter-resolution:" + resolution.resolutionId().value(),
                new EventPayload.Data("run.resume.adapter_dispatch_in_doubt", Map.of(
                        "resolutionId", resolution.resolutionId().value(),
                        "dispatchId", resolution.dispatchId().value(),
                        "resultId", resolution.resultId().value(),
                        "resumeLeaseId", resolution.resumeLeaseId().value(),
                        "reason", resolution.reason())),
                resolution.organizationId(), dispatch.executorId(), null,
                dispatch.agentInstanceId(), null, null, resolution.runId(), dispatch.nodeId(), null);
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-adapter-resolution-" + resolution.resolutionId().value()),
                resolution.organizationId(), resolution.runId(), null, null, null, null, null, null,
                null, null, "RUN_RESUME_ADAPTER_DISPATCH_IN_DOUBT",
                "external read-only adapter outcome is unresolved: "
                        + EvidenceSanitizer.redact(resolution.reason()), now,
                EvidenceStatus.EVIDENCE_GAP, "EXTERNAL_OUTCOME_UNCONFIRMED");
        RunControlJournal.AppendResult appended = journal.append(event, evidence, resolution);
        if (!appended.accepted()) return rejected(appended.reasonCode());
        return new ResolutionResult(Outcome.MARKED_IN_DOUBT, resolution, null);
    }

    private static boolean matches(RunResumeAdapterDispatchResolutionFact value,
                                   MarkCommand command) {
        return value.dispatchId().equals(command.dispatchId())
                && value.resultId().equals(command.resultId())
                && value.resumeLeaseId().equals(command.resumeLeaseId())
                && value.organizationId().equals(command.organizationId())
                && value.runId().equals(command.runId())
                && value.reason().equals(EvidenceSanitizer.redact(command.reason()))
                && value.resolvedBy().equals(command.resolvedBy());
    }

    private static ResolutionResult rejected(String reasonCode) {
        return new ResolutionResult(Outcome.REJECTED, null,
                reasonCode == null || reasonCode.isBlank()
                        ? "RESUME_ADAPTER_RESOLUTION_REJECTED" : reasonCode);
    }

    public enum Outcome {
        MARKED_IN_DOUBT,
        IDEMPOTENT,
        REJECTED
    }

    public record ResolutionResult(Outcome outcome,
                                   RunResumeAdapterDispatchResolutionFact resolution,
                                   String reasonCode) {
        public ResolutionResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.MARKED_IN_DOUBT || outcome == Outcome.IDEMPOTENT)
                    && resolution == null) {
                throw new IllegalArgumentException("accepted resolution needs a fact");
            }
        }
    }

    public record MarkCommand(StableId organizationId, StableId runId, StableId dispatchId,
                              StableId resumeLeaseId, StableId resultId, String reason,
                              String resolvedBy) {
        public MarkCommand {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            dispatchId = Objects.requireNonNull(dispatchId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            resultId = Objects.requireNonNull(resultId);
            reason = requiredText(reason, "reason", 1000);
            resolvedBy = requiredText(resolvedBy, "resolvedBy", 512);
        }

        private static String requiredText(String value, String field, int maxLength) {
            if (value == null || value.isBlank() || !value.equals(value.trim())
                    || value.length() > maxLength) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return value;
        }
    }
}
