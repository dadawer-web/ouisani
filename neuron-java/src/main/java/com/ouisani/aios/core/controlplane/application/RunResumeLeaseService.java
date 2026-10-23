package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.resource.AgentInstanceRef;
import com.ouisani.aios.core.controlplane.domain.resource.AssignmentLease;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;
import com.ouisani.aios.core.persistence.sqlite.SqliteTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Issues a fresh, bounded AgentInstance/AssignmentLease after a successful
 * read-only Resume authorization.  This service only records the new control
 * fact; it never starts an adapter or replays a tool.
 */
public final class RunResumeLeaseService {

    private final SqliteConnectionFactory database;
    private final RunControlJournal journal;
    private final RunResumeAuthorizationRepository authorizations;
    private final RunCheckpointRepository checkpoints;
    private final RunResumeLeaseRepository leases;
    private final RunResumeLeaseInvalidationRepository invalidations;
    private final ApprovalService approvals;
    private final ExecutorRegistry executors;
    private final Clock clock;

    public RunResumeLeaseService(SqliteConnectionFactory database,
                                 RunControlJournal journal,
                                 ApprovalService approvals,
                                 ExecutorRegistry executors,
                                 Clock clock) {
        this.database = Objects.requireNonNull(database, "SQLite database must not be null");
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.approvals = Objects.requireNonNull(approvals, "approval service must not be null");
        this.executors = Objects.requireNonNull(executors, "executor registry must not be null");
        this.clock = Objects.requireNonNull(clock, "resume lease clock must not be null");
        this.authorizations = new RunResumeAuthorizationRepository(database);
        this.checkpoints = new RunCheckpointRepository(database);
        this.leases = new RunResumeLeaseRepository(database);
        this.invalidations = new RunResumeLeaseInvalidationRepository(database);
    }

    public IssueResult issue(IssueCommand command) {
        if (command == null) return rejected("RESUME_LEASE_COMMAND_MISSING");
        Instant now = clock.instant();

        Optional<RunResumeLease> existing = leases.findByAuthorization(
                command.organizationId(), command.runId(), command.authorizationId());
        if (existing.isPresent()) {
            if (invalidations.find(command.organizationId(), command.runId(),
                    existing.get().resumeLeaseId()).isPresent()) {
                return rejected("RESUME_LEASE_INVALIDATED_AFTER_RESTART");
            }
            return existing.get().resumeLeaseId().equals(command.resumeLeaseId())
                    && existing.get().agentInstance().equals(command.newAgentInstance())
                    && existing.get().assignmentLease().equals(command.newAssignmentLease())
                    ? new IssueResult(Outcome.IDEMPOTENT, existing.get(), null)
                    : rejected("RESUME_LEASE_CONFLICT");
        }

        RunResumeAuthorization authorization = authorizations.find(
                command.organizationId(), command.runId(), command.authorizationId()).orElse(null);
        if (authorization == null) return rejected("RESUME_AUTHORIZATION_NOT_FOUND");
        if (!authorization.activeAt(now)) return rejected("RESUME_AUTHORIZATION_EXPIRED");
        if (!authorization.checkpointId().equals(command.checkpointId())
                || !authorization.nodeId().equals(command.nodeId())
                || !authorization.agentInstanceId().equals(command.previousAgentInstanceId())) {
            return rejected("RESUME_AUTHORIZATION_SCOPE_MISMATCH");
        }
        if (!authorization.approvalId().equals(command.approvalId())) {
            return rejected("RESUME_APPROVAL_BINDING_MISMATCH");
        }

        RunCheckpoint checkpoint = checkpoints.find(command.organizationId(), command.runId(),
                command.checkpointId()).orElse(null);
        if (checkpoint == null) return rejected("CHECKPOINT_NOT_FOUND");
        if (checkpoint.replayability() != RunCheckpoint.Replayability.READ_ONLY_REUSABLE) {
            return rejected("RESUME_SIDE_EFFECT_REAUTH_REQUIRED");
        }
        if (!authorization.actionDigest().equals(checkpoint.actionDigest())) {
            return rejected("CHECKPOINT_ACTION_DIGEST_MISMATCH");
        }

        String approvalError = validateApproval(authorization, now);
        if (approvalError != null) return rejected(approvalError);

        if (!command.requestedAt().equals(now)) {
            return rejected("RESUME_LEASE_ISSUED_AT_MISMATCH");
        }
        AgentInstanceFacts previous = findAgentInstance(command.previousAgentInstanceId());
        if (previous == null || !previous.runId().equals(command.runId())
                || !previous.nodeId().equals(command.nodeId())
                || !previous.profileId().equals(command.newAgentInstance().agentProfileId())) {
            return rejected("RESUME_PREVIOUS_AGENT_SCOPE_MISMATCH");
        }
        if (!previous.roleId().equals(command.newAgentInstance().roleId())) {
            return rejected("RESUME_ROLE_MISMATCH");
        }
        if (!command.newAgentInstance().runId().equals(command.runId())
                || !command.newAssignmentLease().runId().equals(command.runId())) {
            return rejected("RESUME_NEW_IDENTITY_SCOPE_MISMATCH");
        }
        if (command.newAgentInstance().agentInstanceId().equals(command.previousAgentInstanceId())
                || command.newAssignmentLease().leaseId().equals(command.previousAssignmentLeaseId())) {
            return rejected("RESUME_OLD_IDENTITY_REUSED");
        }
        if (command.newAgentInstance().parentAgentInstanceId() != null) {
            return rejected("RESUME_PARENT_SCOPE_UNSUPPORTED");
        }

        AssignmentFacts assignment = findAssignment(command.newAssignmentLease().assignmentId());
        if (assignment == null) return rejected("RESUME_ASSIGNMENT_NOT_FOUND");
        if (!assignment.organizationId().equals(command.organizationId())
                || !assignment.profileId().equals(previous.profileId())
                || !assignment.executorId().equals(command.newAgentInstance().executorId())
                || !assignment.roleId().equals(command.newAgentInstance().roleId())) {
            return rejected("RESUME_ASSIGNMENT_SCOPE_MISMATCH");
        }
        if (!assignment.active() || !assignment.validAt(now)) {
            return rejected("RESUME_ASSIGNMENT_NOT_ACTIVE");
        }
        if (assignment.validUntil() != null
                && command.newAssignmentLease().expiresAt().isAfter(
                Instant.ofEpochMilli(assignment.validUntil()))) {
            return rejected("RESUME_LEASE_EXCEEDS_ASSIGNMENT");
        }
        if (!command.newAssignmentLease().isValidAt(now)
                || command.newAssignmentLease().expiresAt().isAfter(authorization.expiresAt())) {
            return rejected("RESUME_LEASE_EXCEEDS_AUTHORIZATION");
        }

        ExecutorRegistry.ExecutorSnapshot executor = executors.find(
                command.newAgentInstance().executorId()).orElse(null);
        if (executor == null || !executor.registration().isAvailable()) {
            return rejected("RESUME_EXECUTOR_NOT_ASSIGNABLE");
        }
        boolean capability = executor.registration().capabilities().stream().anyMatch(value ->
                value.capabilityId().value().equals(authorization.capability())
                        && value.supportsOperation(checkpoint.resourceOperation()));
        if (!capability) return rejected("RESUME_EXECUTOR_CAPABILITY_MISMATCH");

        RunResumeLease lease;
        try {
            lease = RunResumeLease.issue(command.resumeLeaseId(), authorization,
                    command.previousAssignmentLeaseId(), command.newAgentInstance(),
                    command.newAssignmentLease(), now);
        } catch (RuntimeException failure) {
            return rejected("RESUME_LEASE_INVALID");
        }

        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("resume-lease-event-" + command.resumeLeaseId().value()),
                ControlPlaneEvent.Type.RUN_RESUME_LEASE_ISSUED,
                journal.nextSequence(command.organizationId(), command.runId()), now,
                "resume-lease:" + command.resumeLeaseId().value(),
                new EventPayload.Data("run.resume.lease_issued", Map.of(
                        "resumeLeaseId", lease.resumeLeaseId().value(),
                        "authorizationId", lease.authorizationId().value(),
                        "previousAgentInstanceId", lease.previousAgentInstanceId().value(),
                        "agentInstanceId", lease.agentInstance().agentInstanceId().value(),
                        "assignmentLeaseId", lease.assignmentLease().leaseId().value(),
                        "approvalId", lease.approvalId().value(),
                        "replayability", checkpoint.replayability().name())),
                command.organizationId(), lease.agentInstance().executorId(),
                lease.agentInstance().agentProfileId(), lease.agentInstance().agentInstanceId(),
                lease.resourceSpace().resourceSpaceId(), null, command.runId(), command.nodeId(),
                lease.policySet().policySetId());
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-lease-" + command.resumeLeaseId().value()),
                command.organizationId(), command.runId(), null, null, authorization.delegationId(),
                null, authorization.approvalId(), authorization.actionId(), null, null,
                "RUN_RESUME_LEASE_ISSUED",
                "fresh read-only resume lease issued; adapter execution was not started",
                now, EvidenceStatus.VERIFIED, null);
        RunControlJournal.AppendResult appended = journal.append(event, evidence, lease);
        if (!appended.accepted()) return rejected(appended.reasonCode());
        return new IssueResult(Outcome.ISSUED, lease, null);
    }

    private String validateApproval(RunResumeAuthorization authorization, Instant now) {
        ApprovalRequest approval = approvals.findRequest(authorization.approvalId()).orElse(null);
        PolicyDecisionRecord decision = approvals.findDecision(authorization.approvalId()).orElse(null);
        if (approval == null || decision == null) return "RESUME_APPROVAL_NOT_FOUND";
        if (approval.status() != ApprovalStatus.ALLOWED_ONCE
                || decision.effect() != ApprovalEffect.ALLOW_ONCE) {
            return "RESUME_APPROVAL_NOT_ALLOWED";
        }
        if (!approval.expiresAt().isAfter(now) || !decision.expiresAt().isAfter(now)) {
            return "RESUME_APPROVAL_EXPIRED";
        }
        return null;
    }

    private AgentInstanceFacts findAgentInstance(StableId agentInstanceId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT ai.run_id, ai.node_id, ai.agent_profile_id, profile.role_id
                      FROM agent_instances ai
                      JOIN agent_profiles profile ON profile.agent_profile_id = ai.agent_profile_id
                     WHERE ai.agent_instance_id = ?
                    """)) {
                statement.setString(1, agentInstanceId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return null;
                    return new AgentInstanceFacts(new StableId(rows.getString("run_id")),
                            new StableId(rows.getString("node_id")),
                            new StableId(rows.getString("agent_profile_id")),
                            new StableId(rows.getString("role_id")));
                }
            }
        });
    }

    private AssignmentFacts findAssignment(StableId assignmentId) {
        return SqliteTransaction.execute(database, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT assignment.organization_id, assignment.agent_profile_id,
                           assignment.executor_id, assignment.valid_from, assignment.valid_until,
                           profile.role_id, profile.active
                      FROM executor_assignments assignment
                      JOIN agent_profiles profile
                        ON profile.agent_profile_id = assignment.agent_profile_id
                     WHERE assignment.assignment_id = ?
                    """)) {
                statement.setString(1, assignmentId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return null;
                    long validUntilValue = rows.getLong("valid_until");
                    Long validUntil = rows.wasNull() ? null : validUntilValue;
                    return new AssignmentFacts(
                            new StableId(rows.getString("organization_id")),
                            new StableId(rows.getString("agent_profile_id")),
                            new StableId(rows.getString("executor_id")),
                            new StableId(rows.getString("role_id")),
                            rows.getLong("valid_from"), validUntil,
                            rows.getInt("active") == 1);
                }
            }
        });
    }

    private static IssueResult rejected(String reasonCode) {
        return new IssueResult(Outcome.REJECTED, null,
                reasonCode == null || reasonCode.isBlank() ? "RESUME_LEASE_REJECTED" : reasonCode);
    }

    public enum Outcome { ISSUED, IDEMPOTENT, REJECTED }

    public record IssueResult(Outcome outcome, RunResumeLease lease, String reasonCode) {
        public IssueResult {
            outcome = Objects.requireNonNull(outcome);
            if ((outcome == Outcome.ISSUED || outcome == Outcome.IDEMPOTENT)
                    && lease == null) throw new IllegalArgumentException("accepted issue needs a lease");
        }
    }

    public record IssueCommand(
            StableId resumeLeaseId,
            StableId authorizationId,
            StableId organizationId,
            StableId runId,
            StableId checkpointId,
            StableId nodeId,
            StableId previousAgentInstanceId,
            StableId previousAssignmentLeaseId,
            StableId approvalId,
            AgentInstanceRef newAgentInstance,
            AssignmentLease newAssignmentLease,
            Instant requestedAt
    ) {
        public IssueCommand {
            resumeLeaseId = Objects.requireNonNull(resumeLeaseId);
            authorizationId = Objects.requireNonNull(authorizationId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            checkpointId = Objects.requireNonNull(checkpointId);
            nodeId = Objects.requireNonNull(nodeId);
            previousAgentInstanceId = Objects.requireNonNull(previousAgentInstanceId);
            previousAssignmentLeaseId = Objects.requireNonNull(previousAssignmentLeaseId);
            approvalId = Objects.requireNonNull(approvalId);
            newAgentInstance = Objects.requireNonNull(newAgentInstance);
            newAssignmentLease = Objects.requireNonNull(newAssignmentLease);
            requestedAt = Objects.requireNonNull(requestedAt);
        }
    }

    private record AgentInstanceFacts(StableId runId, StableId nodeId,
                                      StableId profileId, StableId roleId) {
    }

    private record AssignmentFacts(StableId organizationId, StableId profileId,
                                   StableId executorId, StableId roleId,
                                   long validFrom, Long validUntil, boolean active) {
        private boolean validAt(Instant instant) {
            long value = instant.toEpochMilli();
            return value >= validFrom && (validUntil == null || value < validUntil);
        }
    }
}
