package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.approval.ApprovalEffect;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalRequest;
import com.ouisani.aios.core.controlplane.domain.approval.ApprovalStatus;
import com.ouisani.aios.core.controlplane.domain.approval.PolicyDecisionRecord;
import com.ouisani.aios.core.controlplane.domain.approval.RiskLevel;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The one persistent approval boundary for the Local Alpha slice.
 *
 * <p>The service has no UI, legacy-bus, adapter or tool dependency.  It only
 * accepts a fixed local-owner approval consumer and always fails closed when
 * that consumer is absent or when any binding field differs.</p>
 */
public final class ApprovalService {

    public static final String LOCAL_OWNER = "local-owner";

    private final PolicyDecisionRepository repository;
    private final Clock clock;
    private final Duration defaultTtl;

    public ApprovalService(SqliteConnectionFactory database, Clock clock, Duration defaultTtl) {
        this.repository = new PolicyDecisionRepository(database);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.defaultTtl = requireTtl(defaultTtl);
        // An ALLOW_ONCE is a process-scoped capability, never a durable grant.
        // A new service instance therefore invalidates outstanding grants before
        // any caller can consume them.  Requests belonging to a recovered
        // Run remain visible as revoked history, but require a new request
        // after the Run is explicitly resumed by a later recovery workflow.
        this.repository.expireDue(this.clock.instant());
        this.repository.invalidateAllowOnceAfterRestart(this.clock.instant());
        this.repository.invalidatePendingForRecoveredRuns(this.clock.instant());
    }

    public ServiceResult<ApprovalRequest> request(RequestCommand command) {
        Objects.requireNonNull(command, "approval request command must not be null");
        Instant now = clock.instant();
        Duration ttl = command.ttl() == null ? defaultTtl : requireTtl(command.ttl());
        ApprovalRequest request = new ApprovalRequest(command.decisionId(), command.organizationId(),
                command.runId(), command.agentInstanceId(), command.actionId(), command.actionDigest(),
                command.parameterSummary(), command.risk(), now, now.plus(ttl), ApprovalStatus.WAITING,
                command.identityChain(), command.capability(), command.resourceTarget(),
                command.policySet(), command.ruleId(), command.requester(),
                command.requiredApproverRole(), null, null, null);
        PolicyDecisionRecord decision = new PolicyDecisionRecord(command.decisionId(),
                command.organizationId(), command.runId(), command.agentInstanceId(),
                command.delegationId(), command.policySet(), command.ruleId(), command.capability(),
                command.resourceSpace(), command.actionDigest(), ApprovalEffect.DENY,
                "WAITING_FOR_APPROVAL", LOCAL_OWNER, now, now.plus(ttl), null,
                command.identityChain(), command.resourceTarget(), command.requester(),
                command.requiredApproverRole());
        PolicyDecisionRepository.CreateResult result = repository.create(request, decision);
        return switch (result.outcome()) {
            case CREATED -> new ServiceResult<>(Outcome.CREATED, result.request(), null);
            case IDEMPOTENT -> new ServiceResult<>(Outcome.IDEMPOTENT, result.request(), null);
            case CONFLICT -> new ServiceResult<>(Outcome.REJECTED, null,
                    result.error().code());
        };
    }

    public ServiceResult<ApprovalRequest> decide(DecisionCommand command) {
        Objects.requireNonNull(command, "approval decision command must not be null");
        Instant now = clock.instant();
        ApprovalEffect effect = ApprovalEffect.safeValueOf(command.response());
        String reason = command.reason() == null || command.reason().isBlank()
                ? effect == ApprovalEffect.ALLOW_ONCE ? "APPROVED_BY_LOCAL_OWNER" : "DENIED"
                : command.reason().trim();
        if (!command.approvalConsumerPresent()) {
            effect = ApprovalEffect.DENY;
            reason = "NO_APPROVAL_CONSUMER";
        } else if (ApprovalEffect.safeValueOf(command.response()) == ApprovalEffect.DENY
                && !"DENY".equalsIgnoreCase(Objects.requireNonNullElse(command.response(), ""))) {
            reason = "UNKNOWN_APPROVAL_RESPONSE";
        }
        PolicyDecisionRepository.DecisionResult result = repository.decide(
                new PolicyDecisionRepository.DecisionCommand(command.decisionId(),
                        command.organizationId(), command.runId(), command.agentInstanceId(),
                        command.actionDigest(), effect, reason, command.approverPrincipal(), now,
                        command.approverRole()));
        if (result.error() != null) {
            return new ServiceResult<>(Outcome.DENIED, null, result.error().code());
        }
        boolean allowed = result.outcome() == PolicyDecisionRepository.DecisionOutcome.ALLOWED_ONCE;
        String decisionReason = result.decision() == null ? reason : result.decision().reason();
        return new ServiceResult<>(allowed ? Outcome.ALLOWED_ONCE : Outcome.DENIED, result.request(),
                allowed ? null : decisionReason);
    }

    public PolicyDecisionRepository.ConsumeResult consume(ConsumeCommand command) {
        Objects.requireNonNull(command, "approval consume command must not be null");
        return repository.consume(new PolicyDecisionRepository.ConsumeCommand(
                command.decisionId(), command.organizationId(), command.runId(),
                command.agentInstanceId(), command.actionId(), command.actionDigest(),
                command.delegationId(), command.policySet(), command.capability(),
                command.resourceSpace(), command.approvalConsumerPresent(), clock.instant(),
                command.identityChain(), command.resourceTarget(), command.requester(),
                command.requiredApproverRole(), command.parameterSummary()));
    }

    public ServiceResult<ApprovalRequest> revoke(RevocationCommand command) {
        Objects.requireNonNull(command, "approval revocation command must not be null");
        PolicyDecisionRepository.RevocationResult result = repository.revoke(
                new PolicyDecisionRepository.RevocationCommand(command.decisionId(),
                        command.organizationId(), command.runId(), command.revokedBy(),
                        command.reason(), clock.instant()));
        if (result.error() != null) {
            return new ServiceResult<>(Outcome.DENIED, result.request(), result.error().code());
        }
        return new ServiceResult<>(Outcome.REVOKED, result.request(), null);
    }

    public Optional<ApprovalRequest> findRequest(StableId decisionId) {
        repository.expireDue(clock.instant());
        return repository.findRequest(decisionId);
    }

    public java.util.List<ApprovalRequest> findRequests(StableId organizationId, StableId runId) {
        repository.expireDue(clock.instant());
        return repository.findRequests(organizationId, runId);
    }

    public java.util.List<ApprovalRequest> findAllRequests() {
        repository.expireDue(clock.instant());
        return repository.findAllRequests();
    }

    public java.util.List<ApprovalRequest> findRequestsForOrganization(StableId organizationId) {
        repository.expireDue(clock.instant());
        return repository.findRequestsForOrganization(organizationId);
    }

    public java.util.List<ApprovalRequest> findRequests(ApprovalFilter filter) {
        Objects.requireNonNull(filter, "approval filter must not be null");
        repository.expireDue(clock.instant());
        return repository.findRequests(new PolicyDecisionRepository.Filter(filter.organizationId(),
                filter.runId(), filter.risk(), filter.status()));
    }

    public Optional<PolicyDecisionRecord> findDecision(StableId decisionId) {
        repository.expireDue(clock.instant());
        return repository.findDecision(decisionId);
    }

    /** Records a policy evaluation that was allowed without human approval. */
    public ServiceResult<PolicyDecisionRecord> recordPolicyDecision(
            PolicyDecisionRecord decision) {
        Objects.requireNonNull(decision, "policy decision must not be null");
        PolicyDecisionRepository.DirectDecisionResult result = repository.recordDirect(decision);
        return switch (result.outcome()) {
            case CREATED -> new ServiceResult<>(Outcome.CREATED, result.decision(), null);
            case IDEMPOTENT -> new ServiceResult<>(Outcome.IDEMPOTENT, result.decision(), null);
            case CONFLICT -> new ServiceResult<>(Outcome.REJECTED, null, result.error().code());
        };
    }

    private static Duration requireTtl(Duration value) {
        Objects.requireNonNull(value, "approval TTL must not be null");
        if (value.isZero() || value.isNegative() || value.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("approval TTL must be between 1ns and 24h");
        }
        return value;
    }

    public enum Outcome { CREATED, IDEMPOTENT, ALLOWED_ONCE, DENIED, REVOKED, REJECTED }

    public record ServiceResult<T>(Outcome outcome, T value, String reasonCode) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome);
            if (outcome == Outcome.CREATED || outcome == Outcome.IDEMPOTENT
                    || outcome == Outcome.ALLOWED_ONCE) {
                value = Objects.requireNonNull(value);
            }
        }
    }

    public record RequestCommand(StableId decisionId, StableId organizationId, StableId runId,
                                 StableId agentInstanceId, StableId actionId, String actionDigest,
                                 String parameterSummary, RiskLevel risk, StableId delegationId,
                                 PolicySetRef policySet, String ruleId, String capability,
                                 ResourceSpaceRef resourceSpace, Duration ttl,
                                 String identityChain, String resourceTarget, String requester,
                                 String requiredApproverRole) {
        public RequestCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionId = Objects.requireNonNull(actionId);
            actionDigest = Objects.requireNonNull(actionDigest);
            parameterSummary = Objects.requireNonNull(parameterSummary);
            risk = Objects.requireNonNull(risk);
            delegationId = Objects.requireNonNull(delegationId);
            policySet = Objects.requireNonNull(policySet);
            ruleId = Objects.requireNonNull(ruleId);
            capability = Objects.requireNonNull(capability);
            resourceSpace = Objects.requireNonNull(resourceSpace);
            identityChain = requireCommandText(identityChain, "identityChain");
            resourceTarget = requireCommandText(resourceTarget, "resourceTarget");
            requester = requireCommandText(requester, "requester");
            requiredApproverRole = requireCommandText(requiredApproverRole,
                    "requiredApproverRole");
        }

        /** Compatibility constructor used by legacy adapters and Stage 1 callers. */
        public RequestCommand(StableId decisionId, StableId organizationId, StableId runId,
                              StableId agentInstanceId, StableId actionId, String actionDigest,
                              String parameterSummary, RiskLevel risk, StableId delegationId,
                              PolicySetRef policySet, String ruleId, String capability,
                              ResourceSpaceRef resourceSpace, Duration ttl) {
            this(decisionId, organizationId, runId, agentInstanceId, actionId, actionDigest,
                    parameterSummary, risk, delegationId, policySet, ruleId, capability,
                    resourceSpace, ttl, "legacy", "legacy.unknown", "legacy.unknown", LOCAL_OWNER);
        }
    }

    public record DecisionCommand(StableId decisionId, StableId organizationId, StableId runId,
                                  StableId agentInstanceId, String actionDigest, String response,
                                  String reason, boolean approvalConsumerPresent,
                                  String approverPrincipal, String approverRole) {
        public DecisionCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionDigest = Objects.requireNonNull(actionDigest);
            approverPrincipal = requireCommandText(approverPrincipal, "approverPrincipal");
            approverRole = requireCommandText(approverRole, "approverRole");
        }

        /** Compatibility constructor preserving the local owner approval API. */
        public DecisionCommand(StableId decisionId, StableId organizationId, StableId runId,
                               StableId agentInstanceId, String actionDigest, String response,
                               String reason, boolean approvalConsumerPresent) {
            this(decisionId, organizationId, runId, agentInstanceId, actionDigest, response,
                    reason, approvalConsumerPresent, LOCAL_OWNER, LOCAL_OWNER);
        }
    }

    public record ConsumeCommand(StableId decisionId, StableId organizationId, StableId runId,
                                 StableId agentInstanceId, StableId actionId, String actionDigest,
                                 StableId delegationId, PolicySetRef policySet, String capability,
                                 ResourceSpaceRef resourceSpace, boolean approvalConsumerPresent,
                                 String identityChain, String resourceTarget, String requester,
                                 String requiredApproverRole, String parameterSummary) {
        public ConsumeCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            agentInstanceId = Objects.requireNonNull(agentInstanceId);
            actionId = Objects.requireNonNull(actionId);
            actionDigest = Objects.requireNonNull(actionDigest);
            delegationId = Objects.requireNonNull(delegationId);
            policySet = Objects.requireNonNull(policySet);
            capability = Objects.requireNonNull(capability);
            resourceSpace = Objects.requireNonNull(resourceSpace);
            identityChain = requireCommandText(identityChain, "identityChain");
            resourceTarget = requireCommandText(resourceTarget, "resourceTarget");
            requester = requireCommandText(requester, "requester");
            requiredApproverRole = requireCommandText(requiredApproverRole,
                    "requiredApproverRole");
            if (parameterSummary != null && parameterSummary.length() > 2048) {
                throw new IllegalArgumentException("parameterSummary is invalid");
            }
        }

        /** Compatibility constructor preserving the existing adapter boundary. */
        public ConsumeCommand(StableId decisionId, StableId organizationId, StableId runId,
                              StableId agentInstanceId, StableId actionId, String actionDigest,
                              StableId delegationId, PolicySetRef policySet, String capability,
                              ResourceSpaceRef resourceSpace, boolean approvalConsumerPresent) {
            this(decisionId, organizationId, runId, agentInstanceId, actionId, actionDigest,
                    delegationId, policySet, capability, resourceSpace, approvalConsumerPresent,
                    "legacy", "legacy.unknown", "legacy.unknown", LOCAL_OWNER, null);
        }
    }

    public record RevocationCommand(StableId decisionId, StableId organizationId, StableId runId,
                                    String revokedBy, String reason) {
        public RevocationCommand {
            decisionId = Objects.requireNonNull(decisionId);
            organizationId = Objects.requireNonNull(organizationId);
            runId = Objects.requireNonNull(runId);
            revokedBy = requireCommandText(revokedBy, "revokedBy");
            reason = requireCommandText(reason, "reason");
        }
    }

    public record ApprovalFilter(StableId organizationId, StableId runId, RiskLevel risk,
                                 ApprovalStatus status) {
    }

    private static String requireCommandText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > 4096) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }
}
