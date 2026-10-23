package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceRecord;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceStatus;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySet;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.event.ControlPlaneEvent;
import com.ouisani.aios.core.controlplane.event.EventEnvelope;
import com.ouisani.aios.core.controlplane.event.EventPayload;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Revalidates a persisted checkpoint before any future manual continuation.
 *
 * <p>This service deliberately stops at an authorization fact. It never
 * calls an adapter, creates a lease, changes Run status, consumes an approval,
 * or replays an action.</p>
 */
public final class RunResumeAuthorizationService {

    private final RunCheckpointRepository checkpoints;
    private final RunResumeAuthorizationRepository authorizations;
    private final RunControlJournal journal;
    private final DelegationLeaseService delegations;
    private final ApprovalService approvals;
    private final ResourceSpaceApplicationService resources;
    private final Clock clock;

    public RunResumeAuthorizationService(SqliteConnectionFactory database,
                                         RunControlJournal journal,
                                         DelegationLeaseService delegations,
                                         ApprovalService approvals,
                                         ResourceSpaceApplicationService resources,
                                         Clock clock) {
        this.checkpoints = new RunCheckpointRepository(database);
        this.authorizations = new RunResumeAuthorizationRepository(database);
        this.journal = Objects.requireNonNull(journal, "run journal must not be null");
        this.delegations = Objects.requireNonNull(delegations,
                "delegation service must not be null");
        this.approvals = Objects.requireNonNull(approvals,
                "approval service must not be null");
        this.resources = Objects.requireNonNull(resources,
                "resource service must not be null");
        this.clock = Objects.requireNonNull(clock, "resume clock must not be null");
    }

    /** Performs all revalidation and records one durable authorization fact. */
    public AuthorizationResult authorize(AuthorizationCommand command) {
        if (command == null) return rejected("RESUME_COMMAND_MISSING");
        Instant now = clock.instant();

        Optional<RunResumeAuthorization> existing = authorizations.find(
                command.organizationId(), command.runId(), command.authorizationId());
        if (existing.isPresent()) {
            RunResumeAuthorization value = existing.get();
            if (!matches(value, command)) return rejected("RESUME_AUTHORIZATION_CONFLICT");
            if (!value.activeAt(now)) return rejected("RESUME_AUTHORIZATION_EXPIRED");
            String approvalError = validateApproval(command, now);
            if (approvalError != null) return rejected(approvalError);
            return new AuthorizationResult(Outcome.IDEMPOTENT, value, null);
        }
        if (authorizations.findByApproval(command.organizationId(), command.runId(),
                command.approvalId()).isPresent()) {
            return rejected("RESUME_APPROVAL_ALREADY_AUTHORIZED");
        }

        String status = journal.currentStatus(command.organizationId(), command.runId()).orElse(null);
        if (!"PAUSED".equals(status) && !"INTERRUPTED".equals(status)) {
            return rejected(status == null ? "RUN_STATUS_NOT_DURABLE" : "RUN_NOT_RESUMABLE");
        }

        RunCheckpoint checkpoint = checkpoints.find(command.organizationId(), command.runId(),
                command.checkpointId()).orElse(null);
        if (checkpoint == null) return rejected("CHECKPOINT_NOT_FOUND");
        if (!checkpoint.nodeId().equals(command.nodeId())) return rejected("CHECKPOINT_NODE_MISMATCH");
        if (checkpoint.replayability() != RunCheckpoint.Replayability.READ_ONLY_REUSABLE) {
            return rejected("RESUME_SIDE_EFFECT_REAUTH_REQUIRED");
        }
        if (checkpoint.actionDigest() == null
                || !checkpoint.actionDigest().equals(command.actionDigest())) {
            return rejected("CHECKPOINT_ACTION_DIGEST_MISMATCH");
        }
        if (checkpoint.actionId() != null && !checkpoint.actionId().equals(command.actionId())) {
            return rejected("CHECKPOINT_ACTION_ID_MISMATCH");
        }

        PolicySet policy = resources.findPolicySet(command.policySet())
                .map(ResourceSpaceRepository.VersionedPolicySet::value).orElse(null);
        if (policy == null) return rejected("RESUME_POLICY_NOT_FOUND");
        if (!policy.organizationId().equals(command.organizationId())) {
            return rejected("RESUME_POLICY_ORGANIZATION_MISMATCH");
        }
        if (!policy.allows(command.resourceSpace().resourceSpaceId(), checkpoint.resourceOperation())) {
            return rejected("RESUME_POLICY_DENIED");
        }
        var resource = resources.findResourceSpace(command.resourceSpace().resourceSpaceId())
                .map(ResourceSpaceRepository.VersionedResourceSpace::value).orElse(null);
        if (resource == null) return rejected("RESUME_RESOURCE_NOT_FOUND");
        if (!resource.organizationId().equals(command.organizationId())) {
            return rejected("RESUME_RESOURCE_ORGANIZATION_MISMATCH");
        }

        DelegationLeaseService.ValidationResult delegation = delegations.validateAction(
                new DelegationLeaseService.ActionContext(command.organizationId(), command.runId(),
                        command.agentInstanceId(), command.delegationId(), command.capability(),
                        new DelegationResourceScope(command.resourceSpace(),
                                Set.of(checkpoint.resourceOperation()))));
        if (!delegation.allowed()) return rejected(delegation.reasonCode());

        String approvalError = validateApproval(command, now);
        if (approvalError != null) return rejected(approvalError);
        ApprovalRequest approval = approvals.findRequest(command.approvalId()).orElseThrow();
        PolicyDecisionRecord decision = approvals.findDecision(command.approvalId()).orElseThrow();
        Instant expiresAt = approval.expiresAt().isBefore(decision.expiresAt())
                ? approval.expiresAt() : decision.expiresAt();
        if (!expiresAt.isAfter(now)) return rejected("RESUME_APPROVAL_EXPIRED");

        RunResumeAuthorization authorization = RunResumeAuthorization.issue(
                command.authorizationId(), command.organizationId(), command.runId(),
                command.checkpointId(), command.nodeId(), command.agentInstanceId(),
                command.actionId(), command.actionDigest(), command.delegationId(),
                command.policySet(), command.capability(), command.resourceSpace(),
                command.approvalId(), checkpoint.replayability(), command.authorizedBy(), now,
                expiresAt);
        EventEnvelope event = new EventEnvelope(
                SchemaVersion.V1_0,
                new StableId("resume-event-" + command.authorizationId().value()),
                ControlPlaneEvent.Type.RUN_RESUME_AUTHORIZED,
                journal.nextSequence(command.organizationId(), command.runId()), now,
                "resume:" + command.authorizationId().value(),
                new EventPayload.Data("run.resume.authorized", Map.of(
                        "authorizationId", command.authorizationId().value(),
                        "checkpointId", command.checkpointId().value(),
                        "approvalId", command.approvalId().value(),
                        "replayability", checkpoint.replayability().name())),
                command.organizationId(), null, null, command.agentInstanceId(),
                command.resourceSpace().resourceSpaceId(), null, command.runId(), command.nodeId(),
                command.policySet().policySetId());
        EvidenceRecord evidence = new EvidenceRecord(
                new StableId("evidence-resume-" + command.authorizationId().value()),
                command.organizationId(), command.runId(), null, null, command.delegationId(),
                command.approvalId(), command.approvalId(), command.actionId(), null, null,
                "RUN_RESUME_AUTHORIZATION",
                "manual continuation authorization recorded; execution was not started",
                now, EvidenceStatus.VERIFIED, null, null);
        RunControlJournal.AppendResult appended = journal.append(event, evidence, authorization);
        if (!appended.accepted()) return rejected(appended.reasonCode());
        return new AuthorizationResult(Outcome.AUTHORIZED, authorization, null);
    }

    private String validateApproval(AuthorizationCommand command, Instant now) {
        ApprovalRequest approval = approvals.findRequest(command.approvalId()).orElse(null);
        PolicyDecisionRecord decision = approvals.findDecision(command.approvalId()).orElse(null);
        if (approval == null || decision == null) return "RESUME_APPROVAL_NOT_FOUND";
        if (approval.status() != ApprovalStatus.ALLOWED_ONCE
                || decision.effect() != ApprovalEffect.ALLOW_ONCE) {
            return "RESUME_APPROVAL_NOT_ALLOWED";
        }
        if (!approval.expiresAt().isAfter(now) || !decision.expiresAt().isAfter(now)) {
            return "RESUME_APPROVAL_EXPIRED";
        }
        if (!approval.organizationId().equals(command.organizationId())
                || !approval.runId().equals(command.runId())
                || !approval.agentInstanceId().equals(command.agentInstanceId())
                || !approval.actionId().equals(command.actionId())
                || !approval.actionDigest().equals(command.actionDigest())
                || !approval.identityChain().equals(command.identityChain())
                || !approval.capability().equals(command.capability())
                || !approval.resourceTarget().equals(command.resourceTarget())
                || !Objects.equals(approval.policyVersion(), command.policySet())
                || !approval.requester().equals(command.requester())
                || !approval.requiredApproverRole().equals(command.requiredApproverRole())
                || !approval.parameterSummary().equals(command.parameterSummary())) {
            return "RESUME_APPROVAL_BINDING_MISMATCH";
        }
        if (!decision.organizationId().equals(command.organizationId())
                || !decision.runId().equals(command.runId())
                || !decision.agentInstanceId().equals(command.agentInstanceId())
                || !decision.delegationId().equals(command.delegationId())
                || !decision.policySet().equals(command.policySet())
                || !decision.capability().equals(command.capability())
                || !decision.resourceSpace().equals(command.resourceSpace())
                || !decision.actionDigest().equals(command.actionDigest())
                || !decision.identityChain().equals(command.identityChain())
                || !decision.resourceTarget().equals(command.resourceTarget())
                || !decision.requester().equals(command.requester())
                || !decision.requiredApproverRole().equals(command.requiredApproverRole())) {
            return "RESUME_POLICY_DECISION_BINDING_MISMATCH";
        }
        return null;
    }

    private static boolean matches(RunResumeAuthorization value, AuthorizationCommand command) {
        return value.organizationId().equals(command.organizationId())
                && value.runId().equals(command.runId())
                && value.checkpointId().equals(command.checkpointId())
                && value.nodeId().equals(command.nodeId())
                && value.agentInstanceId().equals(command.agentInstanceId())
                && value.actionId().equals(command.actionId())
                && value.actionDigest().equals(command.actionDigest())
                && value.delegationId().equals(command.delegationId())
                && value.policySet().equals(command.policySet())
                && value.capability().equals(command.capability())
                && value.resourceSpace().equals(command.resourceSpace())
                && value.approvalId().equals(command.approvalId())
                && value.authorizedBy().equals(command.authorizedBy());
    }

    private static AuthorizationResult rejected(String reasonCode) {
        return new AuthorizationResult(Outcome.REJECTED, null,
                reasonCode == null || reasonCode.isBlank() ? "RESUME_REJECTED" : reasonCode);
    }

    public enum Outcome { AUTHORIZED, IDEMPOTENT, REJECTED }

    public record AuthorizationResult(Outcome outcome, RunResumeAuthorization authorization,
                                       String reasonCode) {
        public AuthorizationResult {
            outcome = Objects.requireNonNull(outcome);
            if (outcome == Outcome.AUTHORIZED || outcome == Outcome.IDEMPOTENT) {
                authorization = Objects.requireNonNull(authorization);
            }
        }
    }

    public record AuthorizationCommand(
            StableId authorizationId,
            StableId organizationId,
            StableId runId,
            StableId checkpointId,
            StableId nodeId,
            StableId agentInstanceId,
            StableId actionId,
            String actionDigest,
            StableId delegationId,
            PolicySetRef policySet,
            String capability,
            ResourceSpaceRef resourceSpace,
            StableId approvalId,
            String identityChain,
            String resourceTarget,
            String requester,
            String requiredApproverRole,
            String parameterSummary,
            String authorizedBy
    ) {
        public AuthorizationCommand {
            authorizationId = Objects.requireNonNull(authorizationId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            checkpointId = Objects.requireNonNull(checkpointId);
            nodeId = Objects.requireNonNull(nodeId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionId = Objects.requireNonNull(actionId);
            actionDigest = requiredText(actionDigest, "actionDigest", 256);
            delegationId = Objects.requireNonNull(delegationId);
            policySet = Objects.requireNonNull(policySet);
            capability = requiredText(capability, "capability", 512);
            resourceSpace = Objects.requireNonNull(resourceSpace);
            approvalId = Objects.requireNonNull(approvalId);
            identityChain = requiredText(identityChain, "identityChain", 4096);
            resourceTarget = requiredText(resourceTarget, "resourceTarget", 2048);
            requester = requiredText(requester, "requester", 512);
            requiredApproverRole = requiredText(requiredApproverRole, "requiredApproverRole", 256);
            parameterSummary = requiredText(parameterSummary, "parameterSummary", 2048);
            authorizedBy = requiredText(authorizedBy, "authorizedBy", 512);
        }

        private static String requiredText(String value, String field, int maxLength) {
            Objects.requireNonNull(value, field + " must not be null");
            if (value.isBlank() || !value.equals(value.trim()) || value.length() > maxLength) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return value;
        }
    }
}
