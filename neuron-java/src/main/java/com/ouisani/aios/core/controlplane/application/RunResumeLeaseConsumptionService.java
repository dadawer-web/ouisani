package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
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

/**
 * Consumes a freshly issued Resume lease exactly once.  This is still a
 * control-plane gate: no Adapter, Tool or WorkflowEngine is called here.
 */
public final class RunResumeLeaseConsumptionService {

    private final RunControlJournal journal;
    private final RunResumeLeaseRepository leases;
    private final RunResumeLeaseInvalidationRepository invalidations;
    private final Clock clock;

    public RunResumeLeaseConsumptionService(SqliteConnectionFactory database,
                                             RunControlJournal journal,
                                             Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.leases = new RunResumeLeaseRepository(database);
        this.invalidations = new RunResumeLeaseInvalidationRepository(database);
        this.clock = Objects.requireNonNull(clock, "resume lease consumption clock must not be null");
    }

    public ConsumeResult consume(ConsumeCommand command) {
        if (command == null) return rejected("RESUME_LEASE_CONSUME_COMMAND_MISSING");
        Instant now = clock.instant();
        Optional<RunResumeLeaseConsumption> existing = leases.findConsumption(
                command.organizationId(), command.runId(), command.resumeLeaseId());
        if (existing.isPresent()) {
            RunResumeLeaseConsumption value = existing.get();
            return matches(value, command)
                    ? new ConsumeResult(Outcome.IDEMPOTENT, value, null)
                    : rejected("RESUME_LEASE_CONSUMPTION_CONFLICT");
        }
        RunResumeLease lease = leases.find(command.organizationId(), command.runId(),
                command.resumeLeaseId()).orElse(null);
        if (lease == null) return rejected("RESUME_LEASE_NOT_FOUND");
        if (invalidations.find(command.organizationId(), command.runId(),
                command.resumeLeaseId()).isPresent()) {
            return rejected("RESUME_LEASE_INVALIDATED_AFTER_RESTART");
        }
        String bindingError = validateBinding(lease, command, now);
        if (bindingError != null) return rejected(bindingError);

        RunResumeLeaseConsumption consumption;
        try {
            consumption = RunResumeLeaseConsumption.issue(command.consumptionId(), lease,
                    command.idempotencyKey(), command.consumedBy(), now);
        } catch (RuntimeException failure) {
            return rejected("RESUME_LEASE_CONSUMPTION_INVALID");
        }
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("resume-lease-consumed-event-" + command.consumptionId().value()),
                ControlPlaneEvent.Type.RUN_RESUME_LEASE_CONSUMED,
                journal.nextSequence(command.organizationId(), command.runId()), now,
                "resume-lease-consumed:" + command.consumptionId().value(),
                new EventPayload.Data("run.resume.lease_consumed", Map.of(
                        "consumptionId", consumption.consumptionId().value(),
                        "resumeLeaseId", consumption.resumeLeaseId().value(),
                        "authorizationId", consumption.authorizationId().value(),
                        "agentInstanceId", consumption.agentInstanceId().value(),
                        "assignmentLeaseId", consumption.assignmentLeaseId().value())),
                command.organizationId(), lease.agentInstance().executorId(),
                lease.agentInstance().agentProfileId(), lease.agentInstance().agentInstanceId(),
                lease.resourceSpace().resourceSpaceId(), null, command.runId(), lease.nodeId(),
                lease.policySet().policySetId());
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-lease-consumed-" + command.consumptionId().value()),
                command.organizationId(), command.runId(), null, null, lease.delegationId(),
                null, lease.approvalId(), null, null, null, "RUN_RESUME_LEASE_CONSUMED",
                "resume lease consumed once; adapter execution was not started", now,
                EvidenceStatus.VERIFIED, null);
        RunControlJournal.AppendResult appended = journal.append(event, evidence, consumption);
        if (!appended.accepted()) return rejected(appended.reasonCode());
        return new ConsumeResult(Outcome.CONSUMED, consumption, null);
    }

    /** Callback guard for future runtime consumers; old or consumed leases fail closed. */
    public CallbackResult validateCallback(LeaseCallback callback) {
        if (callback == null) return new CallbackResult(CallbackOutcome.REJECTED,
                "RESUME_LEASE_CALLBACK_MISSING");
        RunResumeLease lease = leases.find(callback.organizationId(), callback.runId(),
                callback.resumeLeaseId()).orElse(null);
        if (lease == null) return new CallbackResult(CallbackOutcome.REJECTED,
                "RESUME_LEASE_CALLBACK_NOT_FOUND");
        if (invalidations.find(callback.organizationId(), callback.runId(),
                callback.resumeLeaseId()).isPresent()) {
            return new CallbackResult(CallbackOutcome.REJECTED,
                    "RESUME_LEASE_INVALIDATED_AFTER_RESTART");
        }
        if (!lease.authorizationId().equals(callback.authorizationId())
                || !lease.agentInstance().agentInstanceId().equals(callback.agentInstanceId())
                || !lease.assignmentLease().leaseId().equals(callback.assignmentLeaseId())
                || !lease.actionDigest().equals(callback.actionDigest())) {
            return new CallbackResult(CallbackOutcome.REJECTED, "RESUME_LEASE_CALLBACK_BINDING_MISMATCH");
        }
        if (lease.status() == RunResumeLease.Status.CONSUMED) {
            return new CallbackResult(CallbackOutcome.REJECTED, "RESUME_LEASE_ALREADY_CONSUMED");
        }
        if (lease.status() != RunResumeLease.Status.ISSUED
                || !lease.activeAt(callback.observedAt())) {
            return new CallbackResult(CallbackOutcome.REJECTED, "RESUME_LEASE_EXPIRED_OR_REVOKED");
        }
        return new CallbackResult(CallbackOutcome.ACCEPTED, null);
    }

    private static String validateBinding(RunResumeLease lease, ConsumeCommand command,
                                          Instant now) {
        if (!lease.authorizationId().equals(command.authorizationId())
                || !lease.agentInstance().agentInstanceId().equals(command.agentInstanceId())
                || !lease.assignmentLease().leaseId().equals(command.assignmentLeaseId())
                || !lease.actionDigest().equals(command.actionDigest())) {
            return "RESUME_LEASE_BINDING_MISMATCH";
        }
        if (!command.requestedAt().equals(now)) return "RESUME_LEASE_CONSUMED_AT_MISMATCH";
        if (lease.status() != RunResumeLease.Status.ISSUED) {
            return lease.status() == RunResumeLease.Status.CONSUMED
                    ? "RESUME_LEASE_ALREADY_CONSUMED" : "RESUME_LEASE_NOT_ISSUED";
        }
        if (!lease.activeAt(now)) return "RESUME_LEASE_EXPIRED";
        return null;
    }

    private static boolean matches(RunResumeLeaseConsumption value, ConsumeCommand command) {
        return value.consumptionId().equals(command.consumptionId())
                && value.authorizationId().equals(command.authorizationId())
                && value.organizationId().equals(command.organizationId())
                && value.runId().equals(command.runId())
                && value.agentInstanceId().equals(command.agentInstanceId())
                && value.assignmentLeaseId().equals(command.assignmentLeaseId())
                && value.actionDigest().equals(command.actionDigest())
                && value.idempotencyKey().equals(command.idempotencyKey())
                && value.consumedBy().equals(command.consumedBy());
    }

    private static ConsumeResult rejected(String reasonCode) {
        return new ConsumeResult(Outcome.REJECTED, null,
                reasonCode == null || reasonCode.isBlank()
                        ? "RESUME_LEASE_CONSUMPTION_REJECTED" : reasonCode);
    }

    public enum Outcome { CONSUMED, IDEMPOTENT, REJECTED }

    public record ConsumeResult(Outcome outcome, RunResumeLeaseConsumption consumption,
                                String reasonCode) {
        public ConsumeResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.CONSUMED || outcome == Outcome.IDEMPOTENT)
                    && consumption == null) throw new IllegalArgumentException(
                            "accepted consumption needs a fact");
        }
    }

    public record CallbackResult(CallbackOutcome outcome, String reasonCode) {
        public CallbackResult {
            outcome = Objects.requireNonNull(outcome);
        }
    }

    public enum CallbackOutcome { ACCEPTED, REJECTED }

    public record ConsumeCommand(
            StableId consumptionId,
            StableId organizationId,
            StableId runId,
            StableId resumeLeaseId,
            StableId authorizationId,
            StableId agentInstanceId,
            StableId assignmentLeaseId,
            String actionDigest,
            String idempotencyKey,
            String consumedBy,
            Instant requestedAt
    ) {
        public ConsumeCommand {
            consumptionId = Objects.requireNonNull(consumptionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            authorizationId = Objects.requireNonNull(authorizationId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            actionDigest = requiredText(actionDigest, "actionDigest", 256);
            idempotencyKey = requiredText(idempotencyKey, "idempotencyKey", 256);
            consumedBy = requiredText(consumedBy, "consumedBy", 512);
            requestedAt = Objects.requireNonNull(requestedAt);
        }
    }

    public record LeaseCallback(
            StableId organizationId,
            StableId runId,
            StableId resumeLeaseId,
            StableId authorizationId,
            StableId agentInstanceId,
            StableId assignmentLeaseId,
            String actionDigest,
            Instant observedAt
    ) {
        public LeaseCallback {
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            authorizationId = Objects.requireNonNull(authorizationId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            assignmentLeaseId = Objects.requireNonNull(assignmentLeaseId);
            actionDigest = requiredText(actionDigest, "actionDigest", 256);
            observedAt = Objects.requireNonNull(observedAt);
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
