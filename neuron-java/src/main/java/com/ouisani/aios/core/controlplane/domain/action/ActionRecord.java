package com.ouisani.aios.core.controlplane.domain.action;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable durable Action Ledger fact.
 *
 * <p>The older {@code core.action.ActionRecord} remains the undo/rollback
 * compatibility projection.  This record is the control-plane fact source
 * and deliberately carries the full identity and authorization lineage needed
 * to explain one side effect after a process restart.</p>
 */
public record ActionRecord(
        String actionId,
        String idempotencyKey,
        String actionDigest,
        StableId organizationId,
        StableId runId,
        StableId nodeRunId,
        StableId agentInstanceId,
        StableId executorId,
        StableId delegationId,
        StableId policyDecisionId,
        StableId approvalId,
        String tool,
        String capability,
        String target,
        ActionLedgerState state,
        int attempt,
        Instant startedAt,
        Instant finishedAt,
        String resultRef,
        String resultSummary,
        String error,
        long version,
        String ownerToken
) {
    public ActionRecord {
        actionId = text(actionId, "actionId");
        idempotencyKey = text(idempotencyKey, "idempotencyKey");
        actionDigest = text(actionDigest, "actionDigest");
        organizationId = Objects.requireNonNull(organizationId, "organizationId");
        runId = Objects.requireNonNull(runId, "runId");
        nodeRunId = Objects.requireNonNull(nodeRunId, "nodeRunId");
        agentInstanceId = Objects.requireNonNull(agentInstanceId, "agentInstanceId");
        tool = text(tool, "tool");
        capability = text(capability, "capability");
        target = target == null ? "" : target.trim();
        state = Objects.requireNonNull(state, "state");
        if (attempt < 1) throw new IllegalArgumentException("attempt must be positive");
        startedAt = Objects.requireNonNull(startedAt, "startedAt");
        if (finishedAt != null && finishedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("finishedAt must not precede startedAt");
        }
        if (version < 0) throw new IllegalArgumentException("version must not be negative");
        ownerToken = text(ownerToken, "ownerToken");
        resultRef = clean(resultRef);
        resultSummary = clean(resultSummary);
        error = clean(error);
    }

    public boolean completed() {
        return state == ActionLedgerState.COMPLETED;
    }

    public boolean automaticRetryAllowed() {
        return false;
    }

    private static String text(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
        return result;
    }

    private static String clean(String value) {
        return value == null ? null : value.trim().isBlank() ? null : value.trim();
    }
}
