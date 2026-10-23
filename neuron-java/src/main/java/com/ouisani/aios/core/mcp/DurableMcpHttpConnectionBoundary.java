package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Durable composition for one MCP HTTP/SSE connection start.
 *
 * <p>The network transport is not an authorization authority.  This boundary
 * records the canonical route/action facts, claims the shared Action Ledger,
 * and finalizes the connection result without persisting the endpoint or
 * credential material.</p>
 */
public final class DurableMcpHttpConnectionBoundary
        implements McpHttpTransport.CanonicalHttpConnectionBoundary {

    private static final String CAPABILITY = "mcp.http.connect";
    private static final String RESULT_SUMMARY = "mcp http connection start";

    private final ActionLedgerRepository actionLedger;
    private final AdapterExecutionEvidenceRepository evidence;
    private final Clock clock;

    public DurableMcpHttpConnectionBoundary(ActionLedgerRepository actionLedger,
                                            AdapterExecutionEvidenceRepository evidence) {
        this(actionLedger, evidence, Clock.systemUTC());
    }

    public DurableMcpHttpConnectionBoundary(ActionLedgerRepository actionLedger,
                                            AdapterExecutionEvidenceRepository evidence,
                                            Clock clock) {
        this.actionLedger = Objects.requireNonNull(actionLedger,
                "MCP HTTP action ledger must not be null");
        this.evidence = Objects.requireNonNull(evidence,
                "MCP HTTP evidence repository must not be null");
        this.clock = Objects.requireNonNull(clock,
                "MCP HTTP boundary clock must not be null");
    }

    @Override
    public ConnectionClaim claim(McpHttpTransport.CanonicalHttpConnectionContext context,
                                 String endpointDigest) {
        if (context == null || endpointDigest == null
                || !endpointDigest.equals(context.endpointDigest())) {
            return ConnectionClaim.rejected("MCP_HTTP_CANONICAL_CONTEXT_INVALID");
        }
        ActionEnvelope action = context.action();
        try {
            evidence.recordRoute(context.evidenceContext().route());
            evidence.recordAction(context.evidenceContext().action());
            ActionLedgerRepository.ClaimResult claim = actionLedger.claim(
                    new ActionLedgerRepository.ClaimCommand(
                            required(action.actionId(), "actionId"),
                            required(action.idempotencyKey(), "idempotencyKey"),
                            required(action.actionDigest(), "actionDigest"),
                            id(action.tenantId(), "organizationId"),
                            id(action.runId(), "runId"),
                            id(action.nodeId(), "nodeRunId"),
                            id(action.agentId(), "agentInstanceId"),
                            optionalId(action.executorId()),
                            optionalId(action.delegationId()),
                            optionalId(action.policyDecisionId()),
                            optionalId(action.approvalId()),
                            McpHttpTransport.HTTP_CONNECTION_TOOL_NAME, CAPABILITY,
                            required(action.target(), "target"),
                            Math.max(1, action.attempt()), clock.instant()));
            return switch (claim.outcome()) {
                case CLAIMED -> ConnectionClaim.accepted(claim);
                case REPLAY -> ConnectionClaim.replayed(claim);
                case IN_FLIGHT -> ConnectionClaim.rejected("MCP_HTTP_ACTION_IN_FLIGHT");
                case IN_DOUBT -> ConnectionClaim.rejected("MCP_HTTP_ACTION_IN_DOUBT");
                case CONFLICT -> ConnectionClaim.rejected(safeReason(claim.reasonCode(),
                        "MCP_HTTP_ACTION_CONFLICT"));
            };
        } catch (RuntimeException failure) {
            return ConnectionClaim.rejected("MCP_HTTP_CANONICAL_CLAIM_FAILED");
        }
    }

    @Override
    public void started(ConnectionClaim claim,
                        McpHttpTransport.CanonicalHttpConnectionContext context) {
        ActionLedgerRepository.ClaimResult durableClaim = durableClaim(claim);
        try {
            var record = durableClaim.record();
            actionLedger.complete(new ActionLedgerRepository.ActionCompletion(
                    id(context.action().tenantId(), "organizationId"),
                    id(context.action().runId(), "runId"),
                    required(context.action().actionId(), "actionId"),
                    actionLedger.ownerToken(), record.version(),
                    context.evidenceContext().resultId().value(), RESULT_SUMMARY, clock.instant()));
            recordResult(context, "SUCCEEDED", RESULT_SUMMARY);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("MCP_HTTP_START_FACT_FINALIZATION_FAILED", failure);
        }
    }

    @Override
    public void failed(ConnectionClaim claim,
                       McpHttpTransport.CanonicalHttpConnectionContext context,
                       String reasonCode) {
        ActionLedgerRepository.ClaimResult durableClaim = durableClaim(claim);
        try {
            var record = durableClaim.record();
            String safe = safeReason(reasonCode, "MCP_HTTP_CONNECTION_FAILED");
            actionLedger.fail(new ActionLedgerRepository.ActionFailure(
                    id(context.action().tenantId(), "organizationId"),
                    id(context.action().runId(), "runId"),
                    required(context.action().actionId(), "actionId"),
                    actionLedger.ownerToken(), record.version(), safe, clock.instant()));
            recordResult(context, "FAILED", safe);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("MCP_HTTP_START_FAILURE_FINALIZATION_FAILED", failure);
        }
    }

    @Override
    public void inDoubt(ConnectionClaim claim,
                        McpHttpTransport.CanonicalHttpConnectionContext context,
                        String reasonCode) {
        ActionLedgerRepository.ClaimResult durableClaim = durableClaim(claim);
        try {
            var record = durableClaim.record();
            String safe = safeReason(reasonCode, "MCP_HTTP_CONNECTION_EVIDENCE_UNCERTAIN");
            actionLedger.markInDoubt(new ActionLedgerRepository.InDoubtCommand(
                    id(context.action().tenantId(), "organizationId"),
                    id(context.action().runId(), "runId"),
                    required(context.action().actionId(), "actionId"),
                    actionLedger.ownerToken(), record.version(), safe, clock.instant()));
            recordResult(context, "IN_DOUBT", safe);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("MCP_HTTP_START_IN_DOUBT_FINALIZATION_FAILED", failure);
        }
    }

    private void recordResult(McpHttpTransport.CanonicalHttpConnectionContext context,
                              String status, String summary) {
        var action = context.evidenceContext().action();
        var route = context.evidenceContext().route();
        evidence.recordResult(new AdapterExecutionEvidenceRepository.ResultFact(
                context.evidenceContext().resultId(), action.organizationId(), action.runId(),
                action.nodeId(), route.routeDecisionId(), action.delegationId(),
                action.policyDecisionId(), action.approvalId(), action.actionId(),
                action.agentInstanceId(), route.executorId(), status,
                ActionLedgerRepository.sanitize(summary), clock.instant()));
    }

    private static ActionLedgerRepository.ClaimResult durableClaim(ConnectionClaim claim) {
        if (claim != null && claim.handle() instanceof ActionLedgerRepository.ClaimResult result
                && result.record() != null) {
            return result;
        }
        throw new IllegalArgumentException("MCP HTTP durable claim handle is missing");
    }

    private static StableId id(String value, String field) {
        return new StableId(required(value, field));
    }

    private static StableId optionalId(String value) {
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    private static String safeReason(String value, String fallback) {
        return value != null && value.matches("[A-Za-z0-9_:-]{1,128}") ? value : fallback;
    }
}
