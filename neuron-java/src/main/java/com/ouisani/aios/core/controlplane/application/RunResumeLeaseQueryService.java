package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.mission.RunRecord;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only view of Assignment/Resume lease identity after a process
 * boundary.  It deliberately reports invalidation facts instead of inferring
 * eligibility from the current process or from a ThreadLocal.
 */
public final class RunResumeLeaseQueryService {

    private final RunResumeLeaseRepository leases;
    private final RunResumeLeaseInvalidationRepository invalidations;
    private final PolicyDecisionRepository approvals;
    private final MissionPlanRepository runs;
    private final Clock clock;

    public RunResumeLeaseQueryService(SqliteConnectionFactory database) {
        this(database, Clock.systemUTC());
    }

    public RunResumeLeaseQueryService(SqliteConnectionFactory database, Clock clock) {
        Objects.requireNonNull(database, "SQLite database must not be null");
        this.clock = Objects.requireNonNull(clock, "lease query clock must not be null");
        this.leases = new RunResumeLeaseRepository(database);
        this.invalidations = new RunResumeLeaseInvalidationRepository(database);
        this.approvals = new PolicyDecisionRepository(database);
        this.runs = new MissionPlanRepository(database);
    }

    public QueryResult findByRun(StableId organizationId, StableId runId) {
        Objects.requireNonNull(organizationId, "organization id must not be null");
        Objects.requireNonNull(runId, "run id must not be null");
        Optional<RunRecord> run = runs.findRun(runId);
        if (run.isEmpty()) return QueryResult.notFound(organizationId, runId);
        if (!organizationId.equals(run.get().organizationId())) {
            return QueryResult.denied(organizationId, runId);
        }
        Map<StableId, RunResumeLeaseInvalidationFact> invalidatedByLease = new HashMap<>();
        for (RunResumeLeaseInvalidationFact fact : invalidations.findByRun(organizationId, runId)) {
            invalidatedByLease.put(fact.resumeLeaseId(), fact);
        }
        List<LeaseStatus> values = leases.findByRun(organizationId, runId).stream()
                .map(lease -> view(lease, invalidatedByLease.get(lease.resumeLeaseId()), clock.instant()))
                .toList();
        return QueryResult.found(organizationId, runId, run.get().status().name(), values);
    }

    private LeaseStatus view(RunResumeLease lease,
                             RunResumeLeaseInvalidationFact invalidation, Instant now) {
        ApprovalCheck approval = approvalCheck(lease, invalidation, now);
        return new LeaseStatus(
                lease.resumeLeaseId().value(), lease.authorizationId().value(),
                lease.agentInstance().agentInstanceId().value(),
                lease.assignmentLease().leaseId().value(),
                lease.previousAssignmentLeaseId().value(),
                lease.agentInstance().executorId().value(),
                invalidation == null ? lease.status().name() : invalidation.effectiveStatus().name(),
                lease.issuedAt(), lease.assignmentLease().expiresAt(),
                invalidation == null ? null : invalidation.invalidationId().value(),
                invalidation == null ? null : invalidation.reasonCode(),
                invalidation == null ? null : invalidation.invalidatedAt(),
                approval.approvalStatus(), approval.policyDecisionEffect(), approval.canConsume(),
                approval.reasonCode());
    }

    private ApprovalCheck approvalCheck(RunResumeLease lease,
                                        RunResumeLeaseInvalidationFact invalidation,
                                        Instant now) {
        if (invalidation != null) {
            return new ApprovalCheck("NOT_CONSUMABLE", "NOT_CONSUMABLE", false,
                    "RESUME_LEASE_INVALIDATED_AFTER_RESTART");
        }
        if (lease.status() != RunResumeLease.Status.ISSUED) {
            return new ApprovalCheck("UNKNOWN", "UNKNOWN", false, "RESUME_LEASE_NOT_ISSUED");
        }
        ApprovalRequest approval = approvals.findRequest(lease.approvalId()).orElse(null);
        PolicyDecisionRecord decision = approvals.findDecision(lease.approvalId()).orElse(null);
        if (approval == null || decision == null) {
            return new ApprovalCheck("NOT_FOUND", "NOT_FOUND", false, "RESUME_APPROVAL_NOT_FOUND");
        }
        if (!approval.organizationId().equals(lease.organizationId())
                || !approval.runId().equals(lease.runId())
                || !approval.agentInstanceId().equals(lease.previousAgentInstanceId())
                || !approval.actionDigest().equals(lease.actionDigest())
                || !decision.organizationId().equals(lease.organizationId())
                || !decision.runId().equals(lease.runId())
                || !decision.agentInstanceId().equals(lease.previousAgentInstanceId())
                || !decision.delegationId().equals(lease.delegationId())
                || !decision.policySet().equals(lease.policySet())
                || !decision.capability().equals(lease.capability())
                || !decision.resourceSpace().resourceSpaceId()
                .equals(lease.resourceSpace().resourceSpaceId())
                || !decision.actionDigest().equals(lease.actionDigest())) {
            return new ApprovalCheck(approval.status().name(), decision.effect().name(), false,
                    "RESUME_APPROVAL_BINDING_MISMATCH");
        }
        if (approval.status() != ApprovalStatus.ALLOWED_ONCE
                || decision.effect() != ApprovalEffect.ALLOW_ONCE) {
            String reason = approval.status() == ApprovalStatus.REVOKED
                    ? "RESUME_APPROVAL_REVOKED" : "RESUME_APPROVAL_NOT_ALLOWED";
            return new ApprovalCheck(approval.status().name(), decision.effect().name(), false, reason);
        }
        if (!approval.expiresAt().isAfter(now) || !decision.expiresAt().isAfter(now)) {
            return new ApprovalCheck(approval.status().name(), decision.effect().name(), false,
                    "RESUME_APPROVAL_EXPIRED");
        }
        return new ApprovalCheck(approval.status().name(), decision.effect().name(), true, null);
    }

    private record ApprovalCheck(String approvalStatus, String policyDecisionEffect,
                                 boolean canConsume, String reasonCode) {
    }

    public record LeaseStatus(
            String resumeLeaseId,
            String authorizationId,
            String agentInstanceId,
            String assignmentLeaseId,
            String previousAssignmentLeaseId,
            String executorId,
            String status,
            Instant issuedAt,
            Instant expiresAt,
            String invalidationId,
            String invalidationReasonCode,
            Instant invalidatedAt,
            String approvalStatus,
            String policyDecisionEffect,
            boolean approvalCanConsume,
            String approvalIneligibilityReason) {

        public LeaseStatus {
            resumeLeaseId = required(resumeLeaseId, "resumeLeaseId");
            authorizationId = required(authorizationId, "authorizationId");
            agentInstanceId = required(agentInstanceId, "agentInstanceId");
            assignmentLeaseId = required(assignmentLeaseId, "assignmentLeaseId");
            previousAssignmentLeaseId = required(previousAssignmentLeaseId,
                    "previousAssignmentLeaseId");
            executorId = required(executorId, "executorId");
            status = required(status, "status");
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            approvalStatus = required(approvalStatus, "approvalStatus");
            policyDecisionEffect = required(policyDecisionEffect, "policyDecisionEffect");
            if (approvalCanConsume && approvalIneligibilityReason != null) {
                throw new IllegalArgumentException("eligible approval cannot have a rejection reason");
            }
            if (!approvalCanConsume && approvalIneligibilityReason == null) {
                throw new IllegalArgumentException("ineligible approval needs a rejection reason");
            }
            if (invalidationId == null
                    && (invalidationReasonCode != null || invalidatedAt != null)) {
                throw new IllegalArgumentException("invalidation metadata requires an id");
            }
            if (invalidationId != null) {
                required(invalidationId, "invalidationId");
                required(invalidationReasonCode, "invalidationReasonCode");
                Objects.requireNonNull(invalidatedAt, "invalidatedAt");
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

    public record QueryResult(Outcome outcome, StableId organizationId, StableId runId,
                              String runStatus, List<LeaseStatus> leases, String reasonCode) {
        public QueryResult {
            outcome = Objects.requireNonNull(outcome);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            leases = List.copyOf(Objects.requireNonNull(leases));
            if (outcome == Outcome.FOUND) {
                if (runStatus == null || runStatus.isBlank() || !runStatus.equals(runStatus.trim())) {
                    throw new IllegalArgumentException("runStatus must not be blank or padded");
                }
            }
        }

        private static QueryResult found(StableId organizationId, StableId runId, String runStatus,
                                         List<LeaseStatus> leases) {
            return new QueryResult(Outcome.FOUND, organizationId, runId, runStatus, leases, null);
        }

        private static QueryResult notFound(StableId organizationId, StableId runId) {
            return new QueryResult(Outcome.NOT_FOUND, organizationId, runId, null, List.of(),
                    "RUN_NOT_FOUND");
        }

        private static QueryResult denied(StableId organizationId, StableId runId) {
            return new QueryResult(Outcome.DENIED, organizationId, runId, null, List.of(),
                    "ORGANIZATION_SCOPE_DENIED");
        }
    }
}
