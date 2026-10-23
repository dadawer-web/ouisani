package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Durable composition for the MCP stdio process-start boundary.
 *
 * <p>The transport does not decide whether a process may start.  This
 * boundary first records the route/action facts, claims the same durable
 * Action Ledger used by governed tools, and only then lets the transport
 * start the fixed command.  A replay or an uncertain claim never starts a
 * second process.</p>
 */
public final class DurableMcpProcessStartBoundary
        implements McpStdioTransport.CanonicalProcessStartBoundary {

    private static final String CAPABILITY = "mcp.process.start";
    private static final String RESULT_SUMMARY = "mcp stdio process start";

    private final ActionLedgerRepository actionLedger;
    private final AdapterExecutionEvidenceRepository evidence;
    private final Clock clock;

    public DurableMcpProcessStartBoundary(ActionLedgerRepository actionLedger,
                                          AdapterExecutionEvidenceRepository evidence) {
        this(actionLedger, evidence, Clock.systemUTC());
    }

    public DurableMcpProcessStartBoundary(ActionLedgerRepository actionLedger,
                                          AdapterExecutionEvidenceRepository evidence,
                                          Clock clock) {
        this.actionLedger = Objects.requireNonNull(actionLedger,
                "MCP process action ledger must not be null");
        this.evidence = Objects.requireNonNull(evidence,
                "MCP process evidence repository must not be null");
        this.clock = Objects.requireNonNull(clock, "MCP process boundary clock must not be null");
    }

    @Override
    public StartClaim claim(McpStdioTransport.CanonicalProcessStartContext context,
                            List<String> command) {
        if (context == null || command == null || command.isEmpty()) {
            return StartClaim.rejected("MCP_STDIO_CANONICAL_CONTEXT_INVALID");
        }
        ActionEnvelope action = context.action();
        try {
            // These facts are immutable and scope-checked by the repository;
            // raw command contents are deliberately not recorded.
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
                            McpStdioTransport.PROCESS_TOOL_NAME, CAPABILITY,
                            required(action.target(), "target"),
                            Math.max(1, action.attempt()), clock.instant()));
            return switch (claim.outcome()) {
                case CLAIMED -> StartClaim.accepted(claim);
                case REPLAY -> StartClaim.replayed(claim);
                case IN_FLIGHT -> StartClaim.rejected("MCP_STDIO_ACTION_IN_FLIGHT");
                case IN_DOUBT -> StartClaim.rejected("MCP_STDIO_ACTION_IN_DOUBT");
                case CONFLICT -> StartClaim.rejected(safeReason(claim.reasonCode(),
                        "MCP_STDIO_ACTION_CONFLICT"));
            };
        } catch (RuntimeException failure) {
            return StartClaim.rejected("MCP_STDIO_CANONICAL_CLAIM_FAILED");
        }
    }

    @Override
    public void started(StartClaim claim,
                        McpStdioTransport.CanonicalProcessStartContext context) {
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
            throw new IllegalStateException("MCP_STDIO_START_FACT_FINALIZATION_FAILED", failure);
        }
    }

    @Override
    public void failed(StartClaim claim,
                       McpStdioTransport.CanonicalProcessStartContext context,
                       String reasonCode) {
        ActionLedgerRepository.ClaimResult durableClaim = durableClaim(claim);
        try {
            var record = durableClaim.record();
            actionLedger.fail(new ActionLedgerRepository.ActionFailure(
                    id(context.action().tenantId(), "organizationId"),
                    id(context.action().runId(), "runId"),
                    required(context.action().actionId(), "actionId"),
                    actionLedger.ownerToken(), record.version(),
                    safeReason(reasonCode, "MCP_STDIO_PROCESS_START_FAILED"), clock.instant()));
            recordResult(context, "FAILED", safeReason(reasonCode, "MCP_STDIO_PROCESS_START_FAILED"));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("MCP_STDIO_START_FAILURE_FINALIZATION_FAILED", failure);
        }
    }

    @Override
    public void inDoubt(StartClaim claim,
                        McpStdioTransport.CanonicalProcessStartContext context,
                        String reasonCode) {
        ActionLedgerRepository.ClaimResult durableClaim = durableClaim(claim);
        try {
            var record = durableClaim.record();
            actionLedger.markInDoubt(new ActionLedgerRepository.InDoubtCommand(
                    id(context.action().tenantId(), "organizationId"),
                    id(context.action().runId(), "runId"),
                    required(context.action().actionId(), "actionId"),
                    actionLedger.ownerToken(), record.version(),
                    safeReason(reasonCode, "MCP_STDIO_START_EVIDENCE_UNCERTAIN"), clock.instant()));
            recordResult(context, "IN_DOUBT",
                    safeReason(reasonCode, "MCP_STDIO_START_EVIDENCE_UNCERTAIN"));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("MCP_STDIO_START_IN_DOUBT_FINALIZATION_FAILED", failure);
        }
    }

    private void recordResult(McpStdioTransport.CanonicalProcessStartContext context,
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

    private static ActionLedgerRepository.ClaimResult durableClaim(StartClaim claim) {
        if (claim != null && claim.handle() instanceof ActionLedgerRepository.ClaimResult result
                && result.record() != null) {
            return result;
        }
        throw new IllegalArgumentException("MCP durable claim handle is missing");
    }

    private static StableId id(String value, String field) {
        return new StableId(required(value, field));
    }

    private static StableId optionalId(String value) {
        return value == null || value.isBlank() ? null : new StableId(value);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static String safeReason(String value, String fallback) {
        return value != null && value.matches("[A-Za-z0-9_:-]{1,128}") ? value : fallback;
    }
}
