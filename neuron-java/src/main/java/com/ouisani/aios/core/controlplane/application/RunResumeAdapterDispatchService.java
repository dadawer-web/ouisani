package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Persists a read-only Adapter dispatch reservation before the external call. */
public final class RunResumeAdapterDispatchService {

    private final SqliteConnectionFactory database;
    private final RunControlJournal journal;
    private final RunResumeAdapterDispatchRepository dispatches;
    private final Clock clock;

    public RunResumeAdapterDispatchService(SqliteConnectionFactory database,
                                           RunControlJournal journal,
                                           Clock clock) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.dispatches = new RunResumeAdapterDispatchRepository(database);
        this.clock = Objects.requireNonNull(clock, "dispatch clock must not be null");
    }

    public ReserveResult reserve(RunResumeAdapterDispatchFact dispatch) {
        if (dispatch == null) return rejected("RESUME_ADAPTER_DISPATCH_MISSING");
        Optional<RunResumeAdapterDispatchFact> existing = dispatches.find(
                dispatch.organizationId(), dispatch.runId(), dispatch.dispatchId());
        if (existing.isPresent()) {
            return existing.get().equals(dispatch)
                    ? new ReserveResult(Outcome.IDEMPOTENT, existing.get(), null)
                    : rejected("RESUME_ADAPTER_DISPATCH_CONFLICT");
        }
        Instant now = clock.instant();
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("resume-adapter-dispatch-event-" + dispatch.dispatchId().value()),
                ControlPlaneEvent.Type.RUN_RESUME_ADAPTER_DISPATCHED,
                journal.nextSequence(dispatch.organizationId(), dispatch.runId()), now,
                "resume-adapter-dispatch:" + dispatch.dispatchId().value(),
                new EventPayload.Data("run.resume.adapter_dispatched", Map.of(
                        "dispatchId", dispatch.dispatchId().value(),
                        "resultId", dispatch.resultId().value(),
                        "resumeLeaseId", dispatch.resumeLeaseId().value(),
                        "executorId", dispatch.executorId().value(),
                        "adapterType", dispatch.adapterType(),
                        "idempotencyKey", dispatch.idempotencyKey())),
                dispatch.organizationId(), dispatch.executorId(), null,
                dispatch.agentInstanceId(), null, null, dispatch.runId(), dispatch.nodeId(), null);
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-adapter-dispatch-" + dispatch.dispatchId().value()),
                dispatch.organizationId(), dispatch.runId(), null, null, null,
                null, null, null, null, null,
                "RUN_RESUME_ADAPTER_DISPATCHED",
                "read-only adapter dispatch reserved; external call not yet acknowledged", now,
                EvidenceStatus.VERIFIED, null);
        RunControlJournal.AppendResult appended = journal.append(event, evidence, dispatch);
        if (!appended.accepted()) return rejected(appended.reasonCode());
        return new ReserveResult(Outcome.RESERVED, dispatch, null);
    }

    /** Repairs an ACK when a process crashed after the result commit but before a caller observed it. */
    public AcknowledgeResult acknowledgeExisting(RunResumeResultFact result) {
        if (result == null) return new AcknowledgeResult(Outcome.REJECTED,
                "RESUME_ADAPTER_ACK_RESULT_MISSING");
        RunResumeAdapterDispatchFact existing = dispatches.findByLease(result.organizationId(),
                result.runId(), result.resumeLeaseId()).orElse(null);
        if (existing == null) return new AcknowledgeResult(Outcome.REJECTED,
                "RESUME_ADAPTER_DISPATCH_NOT_FOUND");
        RunResumeAdapterDispatchFact acknowledged;
        try {
            acknowledged = existing.acknowledge(result.resultId(), clock.instant());
        } catch (RuntimeException failure) {
            return new AcknowledgeResult(Outcome.REJECTED, "RESUME_ADAPTER_ACK_CONFLICT");
        }
        if (acknowledged == existing) return new AcknowledgeResult(Outcome.IDEMPOTENT, null);
        try {
            RunControlJournal.AppendResult updated = SqliteTransaction.execute(database,
                    connection -> RunResumeAdapterDispatchRepository.acknowledgeOnConnection(
                            connection, result, acknowledged));
            return updated.accepted()
                    ? new AcknowledgeResult(Outcome.ACKNOWLEDGED, null)
                    : new AcknowledgeResult(Outcome.REJECTED, updated.reasonCode());
        } catch (RuntimeException failure) {
            return new AcknowledgeResult(Outcome.REJECTED, "RESUME_ADAPTER_ACK_WRITE_REJECTED");
        }
    }

    private static ReserveResult rejected(String reasonCode) {
        return new ReserveResult(Outcome.REJECTED, null,
                reasonCode == null || reasonCode.isBlank()
                        ? "RESUME_ADAPTER_DISPATCH_REJECTED" : reasonCode);
    }

    public enum Outcome {
        RESERVED,
        IDEMPOTENT,
        ACKNOWLEDGED,
        REJECTED
    }

    public record ReserveResult(Outcome outcome, RunResumeAdapterDispatchFact dispatch,
                                String reasonCode) {
        public ReserveResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.RESERVED || outcome == Outcome.IDEMPOTENT)
                    && dispatch == null) {
                throw new IllegalArgumentException("accepted dispatch needs a fact");
            }
        }
    }

    public record AcknowledgeResult(Outcome outcome, String reasonCode) {
        public AcknowledgeResult {
            outcome = Objects.requireNonNull(outcome);
        }
    }
}
