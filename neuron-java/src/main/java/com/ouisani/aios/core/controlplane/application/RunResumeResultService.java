package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Records the bounded result of an already admitted read-only Resume callback.
 * This service never starts an adapter, advances a node, or replays a tool.
 */
public final class RunResumeResultService {

    private final RunControlJournal journal;
    private final RunResumeLeaseRepository leases;
    private final RunCheckpointRepository checkpoints;
    private final RunResumeResultRepository results;
    private final RunResumeAdapterDispatchRepository dispatches;
    private final ArtifactMetadataRepository artifacts;
    private final Clock clock;

    public RunResumeResultService(SqliteConnectionFactory database,
                                  RunControlJournal journal,
                                  Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.leases = new RunResumeLeaseRepository(database);
        this.checkpoints = new RunCheckpointRepository(database);
        this.results = new RunResumeResultRepository(database);
        this.dispatches = new RunResumeAdapterDispatchRepository(database);
        this.artifacts = new ArtifactMetadataRepository(database);
        this.clock = Objects.requireNonNull(clock, "resume result clock must not be null");
    }

    RunControlJournal journal() {
        return journal;
    }

    public RecordResult record(RecordCommand command) {
        if (command == null) return rejected("RESUME_RESULT_COMMAND_MISSING");
        Instant now = clock.instant();
        Optional<RunResumeResultFact> existing = results.find(command.organizationId(),
                command.runId(), command.resultId());
        if (existing.isPresent()) {
            return matches(existing.get(), command)
                    ? new RecordResult(Outcome.IDEMPOTENT, existing.get(), null)
                    : rejected("RESUME_RESULT_ID_CONFLICT");
        }
        if (results.findByLease(command.organizationId(), command.runId(),
                command.resumeLeaseId()).isPresent()) {
            return rejected("RESUME_RESULT_LEASE_CONFLICT");
        }
        RunResumeLease lease = leases.find(command.organizationId(), command.runId(),
                command.resumeLeaseId()).orElse(null);
        if (lease == null) return rejected("RESUME_RESULT_LEASE_NOT_FOUND");
        RunResumeLeaseConsumption consumption = leases.findConsumption(command.organizationId(),
                command.runId(), command.resumeLeaseId()).orElse(null);
        if (consumption == null) return rejected("RESUME_RESULT_ADMISSION_REQUIRED");
        String leaseError = validateLease(lease, consumption, command);
        if (leaseError != null) return rejected(leaseError);
        RunCheckpoint checkpoint = checkpoints.find(command.organizationId(), command.runId(),
                command.checkpointId()).orElse(null);
        if (checkpoint == null) return rejected("RESUME_RESULT_CHECKPOINT_NOT_FOUND");
        if (!checkpoint.mayReuseReadOnlyResult()
                || !checkpoint.nodeId().equals(command.nodeId())
                || !Objects.equals(checkpoint.actionDigest(), command.actionDigest())
                || !checkpoint.checksumMatches()) {
            return rejected("RESUME_RESULT_CHECKPOINT_NOT_REUSABLE");
        }
        if (!Objects.equals(checkpoint.actionId(), command.actionId())) {
            return rejected("RESUME_RESULT_CHECKPOINT_ACTION_MISMATCH");
        }
        if (command.observedAt().isBefore(consumption.consumedAt())) {
            return rejected("RESUME_RESULT_BEFORE_ADMISSION");
        }
        if (command.observedAt().isAfter(now)) {
            return rejected("RESUME_RESULT_FUTURE_TIMESTAMP");
        }

        boolean evidenceGap = false;
        for (StableId artifactId : command.artifactRefs()) {
            ArtifactRecord artifact = artifacts.find(command.organizationId(), artifactId).orElse(null);
            if (artifact == null || !artifact.metadata().runId().equals(command.runId())) {
                return rejected("RESUME_RESULT_ARTIFACT_NOT_FOUND");
            }
            evidenceGap |= artifact.status() == EvidenceStatus.EVIDENCE_GAP;
        }

        RunResumeResultFact result;
        try {
            result = RunResumeResultFact.issue(command.resultId(), lease, consumption, checkpoint,
                    command.resultStatus(), command.summary(), command.artifactRefs(),
                    command.observedAt(), command.recordedBy());
        } catch (RuntimeException failure) {
            return rejected("RESUME_RESULT_INVALID");
        }
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("resume-result-event-" + command.resultId().value()),
                ControlPlaneEvent.Type.RUN_RESUME_RESULT_RECORDED,
                journal.nextSequence(command.organizationId(), command.runId()), now,
                "resume-result:" + command.resultId().value(),
                new EventPayload.Data("run.resume.result_recorded", Map.of(
                        "resultId", result.resultId().value(),
                        "resumeLeaseId", result.resumeLeaseId().value(),
                        "authorizationId", result.authorizationId().value(),
                        "checkpointId", result.checkpointId().value(),
                        "resultStatus", result.resultStatus().name(),
                        "summary", result.summary(),
                        "artifactRefs", result.artifactRefs().stream()
                                .map(StableId::value).reduce((left, right) -> left + "," + right)
                                .orElse(""))),
                command.organizationId(), lease.agentInstance().executorId(),
                lease.agentInstance().agentProfileId(), lease.agentInstance().agentInstanceId(),
                lease.resourceSpace().resourceSpaceId(), null, command.runId(), command.nodeId(),
                lease.policySet().policySetId());
        StableId artifactAnchor = result.artifactRefs().isEmpty()
                ? null : result.artifactRefs().getFirst();
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-result-" + command.resultId().value()),
                command.organizationId(), command.runId(), artifactAnchor, null,
                lease.delegationId(), lease.approvalId(), lease.approvalId(), checkpoint.actionId(),
                null, null, "RUN_RESUME_RESULT", "read-only resume result "
                + result.resultStatus().name().toLowerCase() + ": " + result.summary(), now,
                evidenceGap ? EvidenceStatus.EVIDENCE_GAP : EvidenceStatus.VERIFIED,
                evidenceGap ? "ARTIFACT_CONTENT_UNVERIFIED" : null, result.resultId());
        Optional<RunResumeAdapterDispatchFact> dispatch = dispatches.findByLease(
                result.organizationId(), result.runId(), result.resumeLeaseId());
        RunControlJournal.AppendResult appended;
        if (dispatch.isPresent()) {
            RunResumeAdapterDispatchFact acknowledged;
            try {
                acknowledged = dispatch.get().acknowledge(result.resultId(), now);
            } catch (RuntimeException failure) {
                return rejected("RESUME_RESULT_DISPATCH_BINDING_MISMATCH");
            }
            appended = journal.append(event, evidence, result, acknowledged);
        } else {
            appended = journal.append(event, evidence, result);
        }
        if (!appended.accepted()) return rejected(appended.reasonCode());
        return new RecordResult(Outcome.RECORDED, result, null);
    }

    private static String validateLease(RunResumeLease lease,
                                        RunResumeLeaseConsumption consumption,
                                        RecordCommand command) {
        if (lease.status() != RunResumeLease.Status.CONSUMED) {
            return "RESUME_RESULT_LEASE_NOT_CONSUMED";
        }
        if (!lease.authorizationId().equals(command.authorizationId())
                || !lease.checkpointId().equals(command.checkpointId())
                || !lease.nodeId().equals(command.nodeId())
                || !lease.agentInstance().agentInstanceId().equals(command.agentInstanceId())
                || !lease.assignmentLease().leaseId().equals(command.assignmentLeaseId())
                || !lease.actionDigest().equals(command.actionDigest())
                || !consumption.authorizationId().equals(command.authorizationId())
                || !consumption.agentInstanceId().equals(command.agentInstanceId())
                || !consumption.assignmentLeaseId().equals(command.assignmentLeaseId())
                || !consumption.actionDigest().equals(command.actionDigest())) {
            return "RESUME_RESULT_ADMISSION_BINDING_MISMATCH";
        }
        return null;
    }

    private static boolean matches(RunResumeResultFact value, RecordCommand command) {
        return value.resumeLeaseId().equals(command.resumeLeaseId())
                && value.authorizationId().equals(command.authorizationId())
                && value.checkpointId().equals(command.checkpointId())
                && value.organizationId().equals(command.organizationId())
                && value.runId().equals(command.runId())
                && value.nodeId().equals(command.nodeId())
                && Objects.equals(value.actionId(), command.actionId())
                && value.agentInstanceId().equals(command.agentInstanceId())
                && value.assignmentLeaseId().equals(command.assignmentLeaseId())
                && value.actionDigest().equals(command.actionDigest())
                && value.resultStatus() == command.resultStatus()
                && value.summary().equals(command.summary())
                && value.artifactRefs().equals(command.artifactRefs())
                && value.observedAt().equals(command.observedAt())
                && value.recordedBy().equals(command.recordedBy());
    }

    private static RecordResult rejected(String reasonCode) {
        return new RecordResult(Outcome.REJECTED, null,
                reasonCode == null || reasonCode.isBlank()
                        ? "RESUME_RESULT_REJECTED" : reasonCode);
    }

    public enum Outcome {
        RECORDED,
        IDEMPOTENT,
        REJECTED
    }

    public record RecordResult(Outcome outcome, RunResumeResultFact result, String reasonCode) {
        public RecordResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.RECORDED || outcome == Outcome.IDEMPOTENT)
                    && result == null) {
                throw new IllegalArgumentException("accepted result needs a fact");
            }
        }
    }

    public record RecordCommand(
            StableId resultId,
            StableId organizationId,
            StableId runId,
            StableId resumeLeaseId,
            StableId authorizationId,
            StableId checkpointId,
            StableId nodeId,
            StableId actionId,
            StableId agentInstanceId,
            StableId assignmentLeaseId,
            String actionDigest,
            RunResumeResultFact.ResultStatus resultStatus,
            String summary,
            List<StableId> artifactRefs,
            Instant observedAt,
            String recordedBy
    ) {
        public RecordCommand {
            resultId = Objects.requireNonNull(resultId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            authorizationId = Objects.requireNonNull(authorizationId);
            checkpointId = Objects.requireNonNull(checkpointId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            actionDigest = requiredText(actionDigest, "actionDigest", 256);
            resultStatus = Objects.requireNonNull(resultStatus);
            summary = EvidenceSanitizer.redact(requiredText(summary, "summary", 2000));
            artifactRefs = artifactRefs == null ? List.of() : List.copyOf(artifactRefs);
            if (artifactRefs.size() > 64 || artifactRefs.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("artifactRefs are invalid");
            }
            observedAt = Objects.requireNonNull(observedAt);
            recordedBy = requiredText(recordedBy, "recordedBy", 512);
        }
    }

    private static String requiredText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return result;
    }
}
