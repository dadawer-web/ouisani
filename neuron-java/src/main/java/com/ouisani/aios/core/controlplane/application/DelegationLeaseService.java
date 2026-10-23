package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationBudget;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationChainSummary;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLease;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationLeaseStatus;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;

import com.ouisani.aios.core.persistence.sqlite.SqliteConnectionFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Application boundary for least-privilege delegation.  It validates the
 * entire root-to-leaf chain on every action and consumes every ancestor in a
 * single SQLite transaction.
 */
public final class DelegationLeaseService {

    private final DelegationLeaseRepository repository;
    private final Clock clock;

    public DelegationLeaseService(SqliteConnectionFactory database, Clock clock) {
        this.repository = new DelegationLeaseRepository(database);
        this.clock = Objects.requireNonNull(clock, "delegation clock must not be null");
        repository.invalidateActiveLeasesAtStartup();
    }

    public Optional<DelegationLease> find(StableId delegationId) {
        return repository.find(delegationId);
    }

    public ServiceResult<DelegationLease> issueRoot(RootRequest request) {
        if (request == null) return denied("DELEGATION_REQUEST_MISSING");
        Instant now = clock.instant();
        String clockError = validateTimes(request.issuedAt(), request.expiresAt(), now);
        if (clockError != null) return denied(clockError);
        if (request.parentDelegationId() != null) return denied("ROOT_PARENT_NOT_ALLOWED");
        if (!validIdentity(request.organizationId(), request.runId(),
                request.delegatorAgentInstanceId(), request.delegateeAgentInstanceId())) {
            return denied("DELEGATION_IDENTITY_OR_SCOPE_INVALID");
        }
        if (request.resourceScope() == null
                || !repository.resourceSpaceBelongsTo(request.organizationId(),
                request.resourceScope().resourceSpace().resourceSpaceId())) {
            return denied("DELEGATION_RESOURCE_NOT_FOUND");
        }
        if (request.budget() == null || request.budget().usedActions() != 0) {
            return denied("DELEGATION_BUDGET_INVALID");
        }
        try {
            DelegationLease lease = new DelegationLease(request.delegationId(), request.organizationId(),
                    request.runId(), null, request.delegatorAgentInstanceId(),
                    request.delegateeAgentInstanceId(), request.capabilitySet(), request.resourceScope(),
                    request.budget(), request.issuedAt(), request.expiresAt(),
                    DelegationLeaseStatus.ACTIVE, request.reason(), 0);
            return insertOrIdempotent(lease);
        } catch (RuntimeException failure) {
            return denied(codeFor(failure, "DELEGATION_REQUEST_INVALID"));
        }
    }

    public ServiceResult<DelegationLease> issueChild(ChildRequest request) {
        if (request == null) return denied("DELEGATION_REQUEST_MISSING");
        Instant now = clock.instant();
        String clockError = validateTimes(request.issuedAt(), request.expiresAt(), now);
        if (clockError != null) return denied(clockError);
        if (request.parentDelegationId() == null) return denied("DELEGATION_PARENT_REQUIRED");

        ChainValidation parentChain = loadChain(request.parentDelegationId(), request.issuedAt());
        if (!parentChain.valid()) return denied(parentChain.reasonCode());
        DelegationLease parent = parentChain.leases().getLast();
        if (!Objects.equals(request.organizationId(), parent.organizationId())
                || !Objects.equals(request.runId(), parent.runId())) {
            return denied("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH");
        }
        if (!Objects.equals(request.delegatorAgentInstanceId(), parent.delegateeAgentInstanceId())) {
            return denied("DELEGATION_DELEGATOR_MISMATCH");
        }
        if (!validIdentity(request.organizationId(), request.runId(),
                request.delegatorAgentInstanceId(), request.delegateeAgentInstanceId())) {
            return denied("DELEGATION_IDENTITY_OR_SCOPE_INVALID");
        }
        if (!repository.resourceSpaceBelongsTo(request.organizationId(),
                parent.resourceScope().resourceSpace().resourceSpaceId())) {
            return denied("DELEGATION_RESOURCE_NOT_FOUND");
        }
        if (request.capabilitySet() == null || !parent.capabilitySet().containsAll(request.capabilitySet())) {
            return denied("DELEGATION_CAPABILITY_EXPANSION");
        }
        if (request.resourceScope() == null || !request.resourceScope().isSubsetOf(parent.resourceScope())) {
            return denied("DELEGATION_RESOURCE_SCOPE_EXPANSION");
        }
        if (request.budget() == null
                || request.budget().maxActions() > parent.budget().remainingActions()) {
            return denied("DELEGATION_BUDGET_EXCEEDED");
        }
        if (request.budget().usedActions() != 0) {
            return denied("DELEGATION_BUDGET_INVALID");
        }
        if (request.expiresAt().isAfter(parent.expiresAt())
                || request.issuedAt().isBefore(parent.issuedAt())) {
            return denied("DELEGATION_TTL_OUTSIDE_PARENT");
        }
        try {
            DelegationLease lease = new DelegationLease(request.delegationId(), request.organizationId(),
                    request.runId(), request.parentDelegationId(), request.delegatorAgentInstanceId(),
                    request.delegateeAgentInstanceId(), request.capabilitySet(), request.resourceScope(),
                    request.budget(), request.issuedAt(), request.expiresAt(),
                    DelegationLeaseStatus.ACTIVE, request.reason(), 0);
            return insertOrIdempotent(lease);
        } catch (RuntimeException failure) {
            return denied(codeFor(failure, "DELEGATION_REQUEST_INVALID"));
        }
    }

    public ServiceResult<DelegationLease> revoke(StableId delegationId,
                                                  long expectedVersion,
                                                  String reason) {
        if (delegationId == null) return denied("DELEGATION_ID_MISSING");
        DelegationLease lease = repository.find(delegationId).orElse(null);
        if (lease == null) return new ServiceResult<>(Outcome.NOT_FOUND, null, "DELEGATION_NOT_FOUND");
        DelegationLeaseRepository.RevokeResult result = repository.revoke(
                delegationId, expectedVersion, reason);
        if (!result.revoked()) {
            return new ServiceResult<>(Outcome.CONFLICT, repository.find(delegationId).orElse(lease),
                    result.reasonCode());
        }
        return new ServiceResult<>(Outcome.REVOKED,
                repository.find(delegationId).orElse(lease.withStatus(
                        DelegationLeaseStatus.REVOKED, reason)), result.reasonCode());
    }

    /** Validates all identity, scope, capability, TTL, ancestry and budget facts. */
    public ValidationResult validateAction(ActionContext context) {
        if (!validActionContext(context)) {
            return deniedValidation("DELEGATION_CONTEXT_INVALID", List.of());
        }
        Instant now = clock.instant();
        repository.expireDue(now);
        ChainValidation chain = loadChain(context.delegationId(), now);
        if (!chain.valid()) return deniedValidation(chain.reasonCode(), chain.summaryIds());
        DelegationLease leaf = chain.leases().getLast();
        if (!context.organizationId().equals(leaf.organizationId())
                || !context.runId().equals(leaf.runId())) {
            return deniedValidation("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH", chain.summaryIds());
        }
        if (!context.agentInstanceId().equals(leaf.delegateeAgentInstanceId())) {
            return deniedValidation("DELEGATION_DELEGATEE_MISMATCH", chain.summaryIds());
        }
        if (!leaf.capabilitySet().contains(context.capability())) {
            return deniedValidation("DELEGATION_CAPABILITY_MISSING", chain.summaryIds());
        }
        if (!context.resourceScope().isSubsetOf(leaf.resourceScope())) {
            return deniedValidation("DELEGATION_RESOURCE_SCOPE_EXCEEDED", chain.summaryIds());
        }
        return new ValidationResult(true, "DELEGATION_CHAIN_VALID",
                DelegationChainSummary.valid(chain.summaryIds()));
    }

    /** Validates a non-executable message's delegation reference without consuming budget. */
    public ValidationResult validateDelegationReference(StableId organizationId,
                                                         StableId runId,
                                                         StableId agentInstanceId,
                                                         StableId delegationId) {
        if (organizationId == null || runId == null || agentInstanceId == null
                || delegationId == null) {
            return deniedValidation("DELEGATION_CONTEXT_INVALID", List.of());
        }
        Instant now = clock.instant();
        repository.expireDue(now);
        ChainValidation chain = loadChain(delegationId, now);
        if (!chain.valid()) return deniedValidation(chain.reasonCode(), chain.summaryIds());
        DelegationLease leaf = chain.leases().getLast();
        if (!organizationId.equals(leaf.organizationId()) || !runId.equals(leaf.runId())) {
            return deniedValidation("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH", chain.summaryIds());
        }
        if (!agentInstanceId.equals(leaf.delegateeAgentInstanceId())) {
            return deniedValidation("DELEGATION_DELEGATEE_MISMATCH", chain.summaryIds());
        }
        return new ValidationResult(true, "DELEGATION_CHAIN_VALID",
                DelegationChainSummary.valid(chain.summaryIds()));
    }

    /**
     * Validates a structured handoff without consuming a delegation budget.
     * The handoff cannot outlive any lease in its root-to-leaf chain; checking
     * only the leaf would allow a child to extend authority after a parent has
     * expired.
     */
    public ValidationResult validateHandoff(StableId organizationId,
                                            StableId runId,
                                            StableId agentInstanceId,
                                            StableId delegationId,
                                            Instant handoffExpiresAt) {
        if (handoffExpiresAt == null) {
            return deniedValidation("DELEGATION_HANDOFF_TTL_INVALID", List.of());
        }
        Instant now = clock.instant();
        if (!handoffExpiresAt.isAfter(now)) {
            return deniedValidation("DELEGATION_HANDOFF_EXPIRED", List.of());
        }
        if (organizationId == null || runId == null || agentInstanceId == null
                || delegationId == null) {
            return deniedValidation("DELEGATION_CONTEXT_INVALID", List.of());
        }
        repository.expireDue(now);
        ChainValidation chain = loadChain(delegationId, now);
        if (!chain.valid()) return deniedValidation(chain.reasonCode(), chain.summaryIds());
        DelegationLease leaf = chain.leases().getLast();
        if (!organizationId.equals(leaf.organizationId()) || !runId.equals(leaf.runId())) {
            return deniedValidation("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH", chain.summaryIds());
        }
        if (!agentInstanceId.equals(leaf.delegateeAgentInstanceId())) {
            return deniedValidation("DELEGATION_DELEGATEE_MISMATCH", chain.summaryIds());
        }
        Instant earliestExpiry = chain.leases().stream()
                .map(DelegationLease::expiresAt)
                .min(Instant::compareTo)
                .orElse(Instant.EPOCH);
        if (handoffExpiresAt.isAfter(earliestExpiry)) {
            return deniedValidation("DELEGATION_HANDOFF_TTL_EXCEEDED", chain.summaryIds());
        }
        return new ValidationResult(true, "DELEGATION_HANDOFF_VALID",
                DelegationChainSummary.valid(chain.summaryIds()));
    }

    /** Revalidates and atomically consumes one unit from every ancestor. */
    public ConsumptionResult consumeAction(ActionContext context) {
        ValidationResult validation = validateAction(context);
        if (!validation.allowed()) {
            return new ConsumptionResult(false, validation.reasonCode(), validation.chain());
        }
        DelegationLeaseRepository.ConsumeResult consumed = repository.consumeChain(
                validation.chain().delegationIds(), clock.instant());
        if (!consumed.consumed()) {
            return new ConsumptionResult(false, consumed.reasonCode(), validation.chain());
        }
        return new ConsumptionResult(true, consumed.reasonCode(), validation.chain());
    }

    public DelegationLeaseRepository repository() {
        return repository;
    }

    private ServiceResult<DelegationLease> insertOrIdempotent(DelegationLease lease) {
        DelegationLease existing = repository.find(lease.delegationId()).orElse(null);
        if (existing != null) {
            return sameIssuance(existing, lease)
                    ? new ServiceResult<>(Outcome.IDEMPOTENT, existing, "DELEGATION_IDEMPOTENT")
                    : new ServiceResult<>(Outcome.CONFLICT, existing, "DELEGATION_ID_CONFLICT");
        }
        try {
            repository.insert(lease);
            return new ServiceResult<>(Outcome.ISSUED, lease, "DELEGATION_ISSUED");
        } catch (DelegationLeaseRepository.RepositoryException failure) {
            DelegationLease raced = repository.find(lease.delegationId()).orElse(null);
            if (raced != null && sameIssuance(raced, lease)) {
                return new ServiceResult<>(Outcome.IDEMPOTENT, raced, "DELEGATION_IDEMPOTENT");
            }
            return new ServiceResult<>(Outcome.CONFLICT, raced, "DELEGATION_ID_CONFLICT");
        }
    }

    private ChainValidation loadChain(StableId leafId, Instant at) {
        if (leafId == null || at == null) {
            return ChainValidation.denied("DELEGATION_CHAIN_INVALID", List.of());
        }
        List<DelegationLease> reverse = new ArrayList<>();
        Set<StableId> seen = new HashSet<>();
        StableId currentId = leafId;
        while (currentId != null) {
            if (!seen.add(currentId)) {
                return ChainValidation.denied("DELEGATION_CHAIN_CYCLE", idsRootFirst(reverse));
            }
            DelegationLease current = repository.find(currentId).orElse(null);
            if (current == null) {
                return ChainValidation.denied("DELEGATION_PARENT_NOT_FOUND", idsRootFirst(reverse));
            }
            reverse.add(current);
            if (!current.isValidAt(at)) {
                String reason = current.status() == DelegationLeaseStatus.REVOKED
                        ? "DELEGATION_REVOKED" : "DELEGATION_EXPIRED";
                return ChainValidation.denied(reason, idsRootFirst(reverse));
            }
            if (!repository.agentInstanceBelongsTo(current.organizationId(), current.runId(),
                    current.delegatorAgentInstanceId())
                    || !repository.agentInstanceBelongsTo(current.organizationId(), current.runId(),
                    current.delegateeAgentInstanceId())) {
                return ChainValidation.denied("DELEGATION_AGENT_INSTANCE_INVALID",
                        idsRootFirst(reverse));
            }
            currentId = current.parentDelegationId();
        }
        Collections.reverse(reverse);
        for (int index = 1; index < reverse.size(); index++) {
            DelegationLease parent = reverse.get(index - 1);
            DelegationLease child = reverse.get(index);
            if (!parent.organizationId().equals(child.organizationId())
                    || !parent.runId().equals(child.runId())) {
                return ChainValidation.denied("DELEGATION_ORGANIZATION_OR_RUN_MISMATCH",
                        idsRootFirst(reverse));
            }
            if (!parent.delegateeAgentInstanceId().equals(child.delegatorAgentInstanceId())) {
                return ChainValidation.denied("DELEGATION_DELEGATOR_MISMATCH", idsRootFirst(reverse));
            }
            if (!parent.capabilitySet().containsAll(child.capabilitySet())) {
                return ChainValidation.denied("DELEGATION_CAPABILITY_EXPANSION", idsRootFirst(reverse));
            }
            if (!child.resourceScope().isSubsetOf(parent.resourceScope())) {
                return ChainValidation.denied("DELEGATION_RESOURCE_SCOPE_EXPANSION",
                        idsRootFirst(reverse));
            }
            if (child.expiresAt().isAfter(parent.expiresAt())
                    || child.issuedAt().isBefore(parent.issuedAt())) {
                return ChainValidation.denied("DELEGATION_TTL_OUTSIDE_PARENT", idsRootFirst(reverse));
            }
        }
        return ChainValidation.valid(reverse);
    }

    private boolean validIdentity(StableId organizationId, StableId runId,
                                  StableId delegator, StableId delegatee) {
        return organizationId != null && runId != null && delegator != null && delegatee != null
                && !delegator.equals(delegatee)
                && repository.agentInstanceBelongsTo(organizationId, runId, delegator)
                && repository.agentInstanceBelongsTo(organizationId, runId, delegatee);
    }

    private static boolean validActionContext(ActionContext context) {
        return context != null && context.organizationId() != null && context.runId() != null
                && context.agentInstanceId() != null && context.delegationId() != null
                && context.capability() != null && !context.capability().isBlank()
                && context.resourceScope() != null;
    }

    private static String validateTimes(Instant issuedAt, Instant expiresAt, Instant now) {
        if (issuedAt == null || expiresAt == null) return "DELEGATION_CLOCK_INVALID";
        if (issuedAt.isAfter(now)) return "DELEGATION_ISSUED_IN_FUTURE";
        if (!expiresAt.isAfter(issuedAt)) return "DELEGATION_CLOCK_INVALID";
        return null;
    }

    private static boolean sameIssuance(DelegationLease left, DelegationLease right) {
        return left.status() == DelegationLeaseStatus.ACTIVE
                && right.status() == DelegationLeaseStatus.ACTIVE
                && Objects.equals(left.organizationId(), right.organizationId())
                && Objects.equals(left.runId(), right.runId())
                && Objects.equals(left.parentDelegationId(), right.parentDelegationId())
                && Objects.equals(left.delegatorAgentInstanceId(), right.delegatorAgentInstanceId())
                && Objects.equals(left.delegateeAgentInstanceId(), right.delegateeAgentInstanceId())
                && Objects.equals(left.capabilitySet(), right.capabilitySet())
                && Objects.equals(left.resourceScope(), right.resourceScope())
                && Objects.equals(left.budget(), right.budget())
                && Objects.equals(left.issuedAt(), right.issuedAt())
                && Objects.equals(left.expiresAt(), right.expiresAt())
                && Objects.equals(left.reason(), right.reason());
    }

    private static List<StableId> idsRootFirst(List<DelegationLease> leases) {
        List<StableId> ids = leases.stream().map(DelegationLease::delegationId).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        Collections.reverse(ids);
        return List.copyOf(ids);
    }

    private static String codeFor(RuntimeException failure, String fallback) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return fallback;
        String code = message.split(":", 2)[0].trim();
        return code.matches("[A-Z0-9_:-]+") ? code : fallback;
    }

    private static <T> ServiceResult<T> denied(String code) {
        return new ServiceResult<>(Outcome.DENIED, null, code);
    }

    private static ValidationResult deniedValidation(String code, List<StableId> ids) {
        return new ValidationResult(false, code, DelegationChainSummary.denied(ids, code));
    }

    public enum Outcome { ISSUED, IDEMPOTENT, REVOKED, DENIED, NOT_FOUND, CONFLICT }

    public record ServiceResult<T>(Outcome outcome, T value, String reasonCode) {
        public ServiceResult {
            outcome = Objects.requireNonNull(outcome);
            reasonCode = Objects.requireNonNull(reasonCode);
        }
    }

    public record RootRequest(StableId delegationId,
                              StableId organizationId,
                              StableId runId,
                              StableId parentDelegationId,
                              StableId delegatorAgentInstanceId,
                              StableId delegateeAgentInstanceId,
                              Set<String> capabilitySet,
                              DelegationResourceScope resourceScope,
                              DelegationBudget budget,
                              Instant issuedAt,
                              Instant expiresAt,
                              String reason) {
    }

    public record ChildRequest(StableId delegationId,
                               StableId organizationId,
                               StableId runId,
                               StableId parentDelegationId,
                               StableId delegatorAgentInstanceId,
                               StableId delegateeAgentInstanceId,
                               Set<String> capabilitySet,
                               DelegationResourceScope resourceScope,
                               DelegationBudget budget,
                               Instant issuedAt,
                               Instant expiresAt,
                               String reason) {
    }

    public record ActionContext(StableId organizationId,
                                StableId runId,
                                StableId agentInstanceId,
                                StableId delegationId,
                                String capability,
                                DelegationResourceScope resourceScope) {
    }

    public record ValidationResult(boolean allowed,
                                   String reasonCode,
                                   DelegationChainSummary chain) {
        public ValidationResult {
            reasonCode = Objects.requireNonNull(reasonCode);
            chain = Objects.requireNonNull(chain);
        }
    }

    public record ConsumptionResult(boolean consumed,
                                    String reasonCode,
                                    DelegationChainSummary chain) {
        public ConsumptionResult {
            reasonCode = Objects.requireNonNull(reasonCode);
            chain = Objects.requireNonNull(chain);
        }
    }

    private record ChainValidation(boolean valid, String reasonCode,
                                   List<DelegationLease> leases,
                                   List<StableId> summaryIds) {
        private ChainValidation {
            reasonCode = Objects.requireNonNull(reasonCode);
            leases = List.copyOf(leases);
            summaryIds = List.copyOf(summaryIds);
        }

        static ChainValidation valid(List<DelegationLease> leases) {
            return new ChainValidation(true, "DELEGATION_CHAIN_VALID", leases,
                    leases.stream().map(DelegationLease::delegationId).toList());
        }

        static ChainValidation denied(String reasonCode, List<StableId> ids) {
            return new ChainValidation(false, reasonCode, List.of(), ids);
        }
    }
}
