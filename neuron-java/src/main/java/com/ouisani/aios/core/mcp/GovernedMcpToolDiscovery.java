package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.controlplane.application.ActionLedgerRepository;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import com.ouisani.aios.core.tool.ToolOutput;

import java.util.Objects;

/**
 * Governed, fixed-client MCP capability discovery.
 *
 * <p>{@code tools/list} is a read-only protocol request, but it still crosses
 * a remote/process boundary and may expose a server's capability surface.
 * This facade therefore requires the same request-scoped identity,
 * delegation, policy, Action Ledger and reverse Evidence context as an MCP
 * execution.  The client is fixed at construction; there is no registry
 * lookup or fallback inside the operation.</p>
 */
public final class GovernedMcpToolDiscovery {

    public static final String TOOL_NAME = McpDiscoveryExecutionContext.DISCOVERY_TOOL_NAME;
    private static final String METHOD = "tools/list";

    private final McpClient fixedClient;
    private final String boundServerName;
    private final GovernedToolExecutor governedTools;
    private final ActionLedgerRepository actionLedger;
    private final AdapterExecutionEvidenceRepository evidence;
    private final Tool<DiscoveryInput> fixedTool = new DiscoveryTool();

    public GovernedMcpToolDiscovery(McpClient fixedClient,
                                    ActionGate actionGate,
                                    DelegationLeaseService delegationLeases,
                                    ActionLedgerRepository actionLedger,
                                    AdapterExecutionEvidenceRepository evidence) {
        this.fixedClient = Objects.requireNonNull(fixedClient,
                "MCP discovery client must not be null");
        this.boundServerName = fixedClient.serverName();
        this.governedTools = new GovernedToolExecutor(
                Objects.requireNonNull(actionGate, "MCP discovery action gate must not be null"),
                Objects.requireNonNull(delegationLeases,
                        "MCP discovery delegation service must not be null"),
                Objects.requireNonNull(actionLedger,
                        "MCP discovery action ledger must not be null"));
        this.actionLedger = actionLedger;
        this.evidence = Objects.requireNonNull(evidence,
                "MCP discovery evidence repository must not be null");
    }

    /**
     * Lists tools through the fixed client after the complete canonical gate.
     * The raw server response is returned only to the immediate authorized
     * caller; durable records retain bounded summaries and references.
     */
    public DiscoveryResult execute(McpDiscoveryExecutionContext context) {
        String structuralFailure = validate(context);
        if (structuralFailure != null) return rejected(structuralFailure);

        try {
            evidence.recordRoute(context.evidenceContext().route());
            evidence.recordAction(context.evidenceContext().action());
        } catch (RuntimeException failure) {
            return rejected("mcp_discovery_evidence_precondition_failed");
        }

        GovernedToolExecutor.ExecutionResult governance;
        try {
            invocationContext.set(context);
            governance = governedTools.execute(
                    context.action(), fixedTool, new DiscoveryInput(boundServerName),
                    new ToolContext(context.action().agentId(), null, ""),
                    context.permissionChecker(), context.delegationContext());
        } catch (RuntimeException failure) {
            return recordRejected(context, "mcp_discovery_execution_failed");
        } finally {
            invocationContext.remove();
        }

        String response = governance.output() == null ? "" : governance.output().toText();
        String reasonCode = governance.success()
                ? (governance.duplicate() ? "MCP_DISCOVERY_REPLAYED" : "MCP_DISCOVERY_COMPLETED")
                : safeReason(governance.errorCode());
        String evidenceError = recordResult(context, governance, reasonCode);
        if (evidenceError != null) {
            return new DiscoveryResult(false, governance.duplicate(), evidenceError, "", true);
        }
        if (!governance.success()) {
            return new DiscoveryResult(false, governance.duplicate(), reasonCode, "", false);
        }
        return new DiscoveryResult(true, governance.duplicate(), reasonCode,
                response == null ? "" : response, false);
    }

    public String fixedServerName() {
        return boundServerName;
    }

    public ActionLedgerRepository actionLedger() {
        return actionLedger;
    }

    private String validate(McpDiscoveryExecutionContext context) {
        if (context == null) return "mcp_discovery_governance_context_required";
        if (!Objects.equals(boundServerName, context.serverName())) {
            return "mcp_discovery_server_binding_mismatch";
        }
        return null;
    }

    private DiscoveryResult recordRejected(McpDiscoveryExecutionContext context, String reason) {
        String evidenceError = recordResult(context, null, reason);
        return new DiscoveryResult(false, false,
                evidenceError == null ? reason : evidenceError, "", evidenceError != null);
    }

    private String recordResult(McpDiscoveryExecutionContext context,
                                GovernedToolExecutor.ExecutionResult governance,
                                String reasonCode) {
        String status;
        if (governance != null && governance.success()) status = "SUCCEEDED";
        else if (governance != null && governance.executed()) status = "FAILED";
        else status = "REJECTED";
        String summary = status.equals("SUCCEEDED")
                ? "mcp tools/list completed"
                : EvidenceSanitizer.redact("mcp tools/list " + status);
        AdapterExecutionEvidenceRepository.ActionFact action = context.evidenceContext().action();
        AdapterExecutionEvidenceRepository.RouteFact route = context.evidenceContext().route();
        try {
            evidence.recordResult(new AdapterExecutionEvidenceRepository.ResultFact(
                    context.evidenceContext().resultId(), action.organizationId(), action.runId(),
                    action.nodeId(), route.routeDecisionId(), action.delegationId(),
                    action.policyDecisionId(), action.approvalId(), action.actionId(),
                    action.agentInstanceId(), route.executorId(), status, summary,
                    java.time.Instant.now()));
            return null;
        } catch (RuntimeException failure) {
            return "mcp_discovery_evidence_result_write_failed";
        }
    }

    private static DiscoveryResult rejected(String reason) {
        return new DiscoveryResult(false, false, safeReason(reason), "", false);
    }

    private static String safeReason(String reason) {
        return reason != null && reason.matches("[A-Za-z0-9_:-]{1,128}")
                ? reason : "mcp_discovery_rejected";
    }

    public record DiscoveryResult(boolean success, boolean duplicate, String reasonCode,
                                  String json, boolean evidenceGap) {
        public DiscoveryResult {
            reasonCode = Objects.requireNonNull(reasonCode, "MCP discovery reason must not be null");
            json = json == null ? "" : json;
        }
    }

    private record DiscoveryInput(String serverName) implements ToolInput {
        private DiscoveryInput {
            if (serverName == null || serverName.isBlank()) {
                throw new IllegalArgumentException("MCP discovery server is invalid");
            }
        }

        @Override
        public String toJson() {
            return "{\"serverName\":\"" + serverName.replace("\\", "\\\\")
                    .replace("\"", "\\\"") + "\"}";
        }
    }

    private final class DiscoveryTool implements Tool<DiscoveryInput> {
        @Override public String name() { return TOOL_NAME; }
        @Override public String description() { return "Governed MCP tools/list discovery"; }
        @Override public String inputSchema() {
            return "{\"type\":\"object\",\"required\":[\"serverName\"]}";
        }

        @Override
        public ToolOutput call(DiscoveryInput input, ToolContext context) {
            try {
                GovernedExecutionToken token = context == null
                        ? null : context.governedExecutionToken();
                if (token == null || !token.matches(currentContext().action())) {
                    throw new IllegalArgumentException("MCP_DISCOVERY_TOKEN_INVALID");
                }
                JsonNode result = fixedClient.requestGovernedControl(
                        METHOD, null, 10_000, token, currentContext());
                return ToolOutput.ok(result == null ? "{}" : result.toString());
            } catch (Exception failure) {
                throw new McpDiscoveryTransportException();
            }
        }

        private McpDiscoveryExecutionContext currentContext() {
            // The tool is invoked only from execute(), which binds the
            // request context on the thread through the short-lived holder.
            McpDiscoveryExecutionContext context = invocationContext.get();
            if (context == null) throw new IllegalArgumentException("MCP_DISCOVERY_CONTEXT_MISSING");
            return context;
        }

        @Override public boolean readOnly() { return true; }
    }

    private final ThreadLocal<McpDiscoveryExecutionContext> invocationContext = new ThreadLocal<>();

    private static final class McpDiscoveryTransportException extends RuntimeException {
    }
}
