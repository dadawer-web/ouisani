package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only query boundary for externally dispatched Resume work.
 *
 * <p>This service exposes only stable metadata and the evidence state.  It
 * never acknowledges a dispatch, invokes an Adapter, changes a Lease, or
 * creates a retry opportunity.</p>
 */
public final class RunResumeDispatchQueryService {

    private final RunResumeAdapterDispatchRepository dispatches;
    private final RunResumeAdapterDispatchResolutionRepository resolutions;
    private final EvidenceRepository evidence;
    private final MissionPlanRepository runs;

    public RunResumeDispatchQueryService(SqliteConnectionFactory database) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.dispatches = new RunResumeAdapterDispatchRepository(database);
        this.resolutions = new RunResumeAdapterDispatchResolutionRepository(database);
        this.evidence = new EvidenceRepository(database);
        this.runs = new MissionPlanRepository(database);
    }

    /**
     * Returns pending/in-doubt dispatches by default.  A caller must opt in to
     * acknowledged history so the operational view stays focused on work
     * that still needs external outcome confirmation.
     */
    public QueryResult findByRun(StableId organizationId, StableId runId, String cursor,
                                 int limit, boolean includeAcknowledged) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Optional<RunRecord> run = runs.findRun(runId);
        if (run.isEmpty()) return QueryResult.notFound(organizationId, runId);
        if (!organizationId.equals(run.get().organizationId())) {
            return QueryResult.denied(organizationId, runId);
        }
        Map<StableId, RunResumeAdapterDispatchResolutionFact> resolutionsByDispatch =
                new HashMap<>();
        for (RunResumeAdapterDispatchResolutionFact resolution :
                resolutions.findByRun(organizationId, runId)) {
            resolutionsByDispatch.put(resolution.dispatchId(), resolution);
        }
        List<DispatchStatus> values = dispatches.findByRun(organizationId, runId).stream()
                .map(dispatch -> view(organizationId, runId, dispatch,
                        resolutionsByDispatch.get(dispatch.dispatchId())))
                .filter(value -> includeAcknowledged
                        || !"ACKNOWLEDGED".equals(value.status()))
                .toList();
        return QueryResult.found(organizationId, runId, run.get().status().name(),
                ControlPlaneCursor.page(values, cursor, limit));
    }

    private DispatchStatus view(StableId organizationId, StableId runId,
                                RunResumeAdapterDispatchFact dispatch,
                                RunResumeAdapterDispatchResolutionFact resolution) {
        EvidenceRecord evidenceRecord = evidenceFor(organizationId, runId, dispatch, resolution);
        return new DispatchStatus(
                dispatch.dispatchId().value(), dispatch.resultId().value(),
                dispatch.resumeLeaseId().value(), dispatch.checkpointId().value(),
                dispatch.nodeId().value(), dispatch.agentInstanceId().value(),
                dispatch.executorId().value(), dispatch.adapterType(), dispatch.actionDigest(),
                resolution == null ? dispatch.status().name() : resolution.status().name(),
                dispatch.dispatchedAt(), dispatch.acknowledgedAt(),
                resolution == null ? null : resolution.resolutionId().value(),
                resolution == null ? null : resolution.reason(),
                resolution == null ? null : resolution.resolvedBy(),
                resolution == null ? null : resolution.resolvedAt(),
                evidenceRecord == null ? null : evidenceRecord.evidenceId().value(),
                evidenceRecord == null ? "EVIDENCE_GAP" : evidenceRecord.status().name(),
                evidenceRecord == null ? "EVIDENCE_NOT_FOUND" : evidenceRecord.gapCode(),
                resolution != null || dispatch.status() == RunResumeAdapterDispatchFact.Status.DISPATCHED);
    }

    private EvidenceRecord evidenceFor(StableId organizationId, StableId runId,
                                       RunResumeAdapterDispatchFact dispatch,
                                       RunResumeAdapterDispatchResolutionFact resolution) {
        StableId evidenceId = new StableId(resolution == null
                ? "evidence-resume-adapter-dispatch-" + dispatch.dispatchId().value()
                : "evidence-resume-adapter-resolution-" + resolution.resolutionId().value());
        Optional<EvidenceRecord> value = evidence.find(organizationId, evidenceId);
        if (value.isEmpty()) return null;
        EvidenceRecord record = value.get();
        if (!runId.equals(record.runId())) return null;
        return record;
    }

    /** Stable metadata DTO; no parameter body, credentials, or exception text is exposed. */
    public record DispatchStatus(
            String dispatchId,
            String resultId,
            String resumeLeaseId,
            String checkpointId,
            String nodeId,
            String agentInstanceId,
            String executorId,
            String adapterType,
            String actionDigest,
            String status,
            Instant dispatchedAt,
            Instant acknowledgedAt,
            String resolutionId,
            String resolutionReason,
            String resolvedBy,
            Instant resolvedAt,
            String evidenceId,
            String evidenceStatus,
            String evidenceGapCode,
            boolean requiresExternalConfirmation) {

        public DispatchStatus {
            dispatchId = required(dispatchId, "dispatchId");
            resultId = required(resultId, "resultId");
            resumeLeaseId = required(resumeLeaseId, "resumeLeaseId");
            checkpointId = required(checkpointId, "checkpointId");
            nodeId = required(nodeId, "nodeId");
            agentInstanceId = required(agentInstanceId, "agentInstanceId");
            executorId = required(executorId, "executorId");
            adapterType = required(adapterType, "adapterType");
            actionDigest = required(actionDigest, "actionDigest");
            status = required(status, "status");
            dispatchedAt = Objects.requireNonNull(dispatchedAt, "dispatchedAt");
            evidenceStatus = required(evidenceStatus, "evidenceStatus");
            if ("EVIDENCE_GAP".equals(evidenceStatus) && evidenceGapCode == null) {
                evidenceGapCode = "EVIDENCE_NOT_FOUND";
            }
        }

        private static String required(String value, String field) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return value;
        }
    }

    public enum Outcome {
        FOUND,
        NOT_FOUND,
        DENIED
    }

    /** Stable result envelope that makes restart status explicit even for an empty page. */
    public record QueryResult(Outcome outcome, StableId organizationId, StableId runId,
                              String runStatus, ControlPlaneCursor.Page<DispatchStatus> page,
                              String reasonCode) {
        public QueryResult {
            outcome = Objects.requireNonNull(outcome);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            if (outcome == Outcome.FOUND) {
                runStatus = required(runStatus, "runStatus");
                page = Objects.requireNonNull(page);
            }
        }

        private static QueryResult found(StableId organizationId, StableId runId,
                                         String runStatus,
                                         ControlPlaneCursor.Page<DispatchStatus> page) {
            return new QueryResult(Outcome.FOUND, organizationId, runId, runStatus, page, null);
        }

        private static QueryResult notFound(StableId organizationId, StableId runId) {
            return new QueryResult(Outcome.NOT_FOUND, organizationId, runId, null,
                    new ControlPlaneCursor.Page<>(List.of(), null, false),
                    "RUN_NOT_FOUND");
        }

        private static QueryResult denied(StableId organizationId, StableId runId) {
            return new QueryResult(Outcome.DENIED, organizationId, runId, null,
                    new ControlPlaneCursor.Page<>(List.of(), null, false),
                    "ORGANIZATION_SCOPE_DENIED");
        }

        private static String required(String value, String field) {
            if (value == null || value.isBlank() || !value.equals(value.trim())) {
                throw new IllegalArgumentException(field + " must not be blank or padded");
            }
            return value;
        }
    }
}
