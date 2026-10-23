package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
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

import java.io.IOException;
import java.util.Objects;

/**
 * Governed facade for the MCP HTTP {@code tools/call} transport leaf.
 *
 * <p>The transport is fixed at construction and the only POST is made by the
 * fixed Tool after ActionGate, delegation validation, the second digest check
 * and the durable Action Ledger claim.  The legacy {@link McpHttpTransport}
 * method rejects {@code tools/call} unless it reaches this facade.</p>
 */
public final class GovernedMcpHttpTransport {

    public static final String TOOL_NAME = "mcp_http_send";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final McpMessageSender sender;
    private final String boundServerName;
    private final GovernedToolExecutor governedTools;
    private final ActionLedgerRepository actionLedger;
    private final AdapterExecutionEvidenceRepository evidence;
    private final Tool<McpMessageInput> fixedTool;

    public GovernedMcpHttpTransport(McpHttpTransport transport,
                                    ActionGate actionGate,
                                    DelegationLeaseService delegationLeases,
                                    AdapterExecutionEvidenceRepository evidence) {
        this(transport, actionGate, delegationLeases,
                new ActionLedgerRepository(Objects.requireNonNull(evidence,
                        "MCP evidence must not be null").connectionFactory()), evidence);
    }

    /** Explicit durable composition for the migrated MCP HTTP leaf. */
    public GovernedMcpHttpTransport(McpHttpTransport transport,
                                    ActionGate actionGate,
                                    DelegationLeaseService delegationLeases,
                                    ActionLedgerRepository actionLedger,
                                    AdapterExecutionEvidenceRepository evidence) {
        this(httpSender(transport), null,
                new GovernedToolExecutor(actionGate, delegationLeases,
                        Objects.requireNonNull(actionLedger,
                                "durable MCP action ledger must not be null")),
                actionLedger, evidence);
    }

    /**
     * Explicit governed composition for an already connected MCP client.
     * The client remains fixed for the lifetime of this facade; its
     * tools/call request is made only from the governed Tool leaf.
     */
    public GovernedMcpHttpTransport(McpClient client,
                                    ActionGate actionGate,
                                    DelegationLeaseService delegationLeases,
                                    ActionLedgerRepository actionLedger,
                                    AdapterExecutionEvidenceRepository evidence) {
        this(clientSender(client), fixedClientServerName(client),
                new GovernedToolExecutor(actionGate, delegationLeases,
                        Objects.requireNonNull(actionLedger,
                                "durable MCP action ledger must not be null")),
                actionLedger, evidence);
    }

    private GovernedMcpHttpTransport(McpMessageSender sender,
                                     String boundServerName,
                                     GovernedToolExecutor governedTools,
                                     ActionLedgerRepository actionLedger,
                                     AdapterExecutionEvidenceRepository evidence) {
        this.sender = Objects.requireNonNull(sender, "MCP message sender must not be null");
        this.boundServerName = boundServerName;
        this.governedTools = Objects.requireNonNull(governedTools,
                "governed tool executor must not be null");
        this.actionLedger = Objects.requireNonNull(actionLedger,
                "durable MCP action ledger must not be null");
        this.evidence = Objects.requireNonNull(evidence,
                "MCP evidence repository must not be null");
        this.fixedTool = new McpHttpTool();
    }

    /**
     * Sends one MCP JSON-RPC {@code tools/call} message after the complete
     * governance boundary.  Missing context or evidence is a rejection before
     * the transport is touched.
     */
    public ExecutionResult execute(ActionEnvelope envelope,
                                   String jsonMessage,
                                   ToolContext context,
                                   PermissionChecker checker,
                                   DelegationLeaseService.ActionContext delegationContext,
                                   McpExecutionEvidenceContext evidenceContext) {
        String structuralFailure = validateRequest(envelope, jsonMessage, context,
                delegationContext, evidenceContext);
        if (structuralFailure != null) return rejected(structuralFailure);

        McpMessageInput input;
        try {
            input = new McpMessageInput(jsonMessage);
        } catch (RuntimeException failure) {
            return rejected("mcp_message_invalid");
        }
        if (!envelope.actionDigest().equals(envelope.recomputeDigest(input.toJson()))) {
            return rejected("action_digest_invalid");
        }

        try {
            evidence.recordRoute(evidenceContext.route());
            evidence.recordAction(evidenceContext.action());
        } catch (RuntimeException failure) {
            return rejected("evidence_precondition_failed");
        }

        PermissionChecker effectiveChecker = checker == null ? new PermissionChecker() : checker;
        ToolContext canonicalToolContext = (context == null
                ? new ToolContext(envelope.agentId(), null, "") : context)
                .withMcpExecutionContext(new McpToolExecutionContext(
                        envelope, effectiveChecker, delegationContext, evidenceContext));

        GovernedToolExecutor.ExecutionResult governed;
        try {
            governed = governedTools.execute(envelope, fixedTool, input, canonicalToolContext,
                    effectiveChecker,
                    delegationContext);
        } catch (RuntimeException failure) {
            return rejected("governed_execution_failed");
        }

        McpResult mcp = mcpResult(governed);
        String evidenceError = recordResult(evidenceContext, mcp, governed);
        if (evidenceError != null) {
            return new ExecutionResult(mcp, governed, evidenceError, true);
        }
        return new ExecutionResult(mcp, governed,
                governed.success() ? "MCP_EXECUTED" : safeGovernanceCode(governed), false);
    }

    public String fixedToolName() {
        return fixedTool.name();
    }

    public ActionLedgerRepository actionLedger() {
        return actionLedger;
    }

    private String validateRequest(ActionEnvelope envelope,
                                   String jsonMessage,
                                   ToolContext context,
                                   DelegationLeaseService.ActionContext delegationContext,
                                   McpExecutionEvidenceContext evidenceContext) {
        if (envelope == null) return "missing_action_envelope";
        if (jsonMessage == null || jsonMessage.isBlank()) return "mcp_message_missing";
        if (!McpHttpTransport.isToolCallMessage(jsonMessage)) {
            return "mcp_tools_call_required";
        }
        String messageShapeFailure = validateMessageShape(jsonMessage);
        if (messageShapeFailure != null) return messageShapeFailure;
        if (boundServerName != null && !targetBelongsToServer(envelope, boundServerName)) {
            return "mcp_server_binding_mismatch";
        }
        String targetToolFailure = validateTargetTool(envelope, jsonMessage);
        if (targetToolFailure != null) return targetToolFailure;
        if (context == null || !envelope.agentId().equals(context.agentId())) {
            return "mcp_identity_missing_or_mismatched";
        }
        if (!TOOL_NAME.equals(envelope.toolName())) return "mcp_tool_binding_mismatch";
        if (delegationContext == null) return "delegation_context_missing";
        if (evidenceContext == null || !evidenceContext.matches(envelope)) {
            return "evidence_context_missing_or_mismatched";
        }
        return null;
    }

    private String validateMessageShape(String jsonMessage) {
        try {
            JsonNode root = MAPPER.readTree(jsonMessage);
            JsonNode params = root.path("params");
            if (!params.isObject()
                    || !params.path("name").isTextual()
                    || params.path("name").asText().isBlank()
                    || !params.path("arguments").isObject()) {
                return "mcp_request_shape_invalid";
            }
            return null;
        } catch (Exception failure) {
            return "mcp_message_invalid";
        }
    }

    private boolean targetBelongsToServer(ActionEnvelope envelope, String serverName) {
        String target = envelope.target();
        return target != null && target.startsWith("mcp://" + serverName + "/");
    }

    private String validateTargetTool(ActionEnvelope envelope, String jsonMessage) {
        try {
            String target = envelope.target();
            String targetPrefix = "mcp://";
            if (target == null || !target.startsWith(targetPrefix)) {
                return "mcp_target_invalid";
            }
            JsonNode params = MAPPER.readTree(jsonMessage).path("params");
            String serverAndTool = target.substring(targetPrefix.length());
            int separator = serverAndTool.indexOf('/');
            if (separator <= 0 || separator == serverAndTool.length() - 1
                    || serverAndTool.indexOf('/', separator + 1) >= 0) {
                return "mcp_target_invalid";
            }
            String server = serverAndTool.substring(0, separator);
            String tool = serverAndTool.substring(separator + 1);
            return target.equals(targetPrefix + server + "/" + tool)
                    && tool.equals(params.path("name").asText())
                    ? null : "mcp_target_tool_mismatch";
        } catch (Exception failure) {
            return "mcp_target_invalid";
        }
    }

    private String recordResult(McpExecutionEvidenceContext context,
                                McpResult mcp,
                                GovernedToolExecutor.ExecutionResult governed) {
        String status;
        if (governed.duplicate()) {
            status = mcp.success() ? "SUCCEEDED" : "FAILED";
        } else if (!governed.executed()) {
            status = "REJECTED";
        } else if (mcp.success()) {
            status = "SUCCEEDED";
        } else {
            status = "FAILED";
        }
        String summary = mcp.success()
                ? "mcp http tools/call completed"
                : EvidenceSanitizer.redact("mcp http tools/call " + status);
        AdapterExecutionEvidenceRepository.ActionFact action = context.action();
        AdapterExecutionEvidenceRepository.RouteFact route = context.route();
        try {
            evidence.recordResult(new AdapterExecutionEvidenceRepository.ResultFact(
                    context.resultId(), action.organizationId(), action.runId(), action.nodeId(),
                    route.routeDecisionId(), action.delegationId(), action.policyDecisionId(),
                    action.approvalId(), action.actionId(), action.agentInstanceId(),
                    route.executorId(), status, summary, java.time.Instant.now()));
            return null;
        } catch (RuntimeException failure) {
            return "evidence_result_write_failed";
        }
    }

    private static McpResult mcpResult(GovernedToolExecutor.ExecutionResult governed) {
        if (governed == null) return McpResult.failure("mcp_execution_rejected");
        if (governed.output() instanceof McpToolOutput output) return output.result();
        if (governed.duplicate() && governed.success()) {
            return McpResult.success("mcp result replayed");
        }
        String code = governed.errorCode() == null ? "mcp_execution_rejected" : governed.errorCode();
        return McpResult.failure(code);
    }

    private static String safeGovernanceCode(GovernedToolExecutor.ExecutionResult result) {
        String code = result.errorCode();
        if (code == null || code.isBlank() || !code.matches("[a-z0-9_:-]{1,128}")) {
            return "mcp_execution_rejected";
        }
        return code;
    }

    private static ExecutionResult rejected(String code) {
        String safe = code == null || !code.matches("[a-z0-9_:-]{1,128}")
                ? "mcp_execution_rejected" : code;
        return new ExecutionResult(McpResult.failure(safe), null, safe, false);
    }

    String boundServerName() {
        return boundServerName;
    }

    private static McpMessageSender httpSender(McpHttpTransport transport) {
        McpHttpTransport fixed = Objects.requireNonNull(transport,
                "MCP HTTP transport must not be null");
        return (message, ignoredContext) -> {
            fixed.sendGoverned(message);
            return "mcp http message sent";
        };
    }

    private static String fixedClientServerName(McpClient client) {
        return Objects.requireNonNull(client, "MCP client must not be null").serverName();
    }

    private static McpMessageSender clientSender(McpClient client) {
        McpClient fixed = Objects.requireNonNull(client, "MCP client must not be null");
        return (message, context) -> {
            JsonNode root = MAPPER.readTree(message);
            JsonNode params = root.path("params");
            if (!params.isObject() || !params.path("name").isTextual()
                    || !params.path("arguments").isObject()) {
                throw new IOException("MCP client request shape invalid");
            }
            if (context == null || context.governedExecutionToken() == null
                    || context.mcpExecutionContext() == null) {
                throw new IOException("MCP_GOVERNANCE_CONTEXT_REQUIRED");
            }
            JsonNode result = fixed.requestGoverned("tools/call", params, 30_000,
                    context.governedExecutionToken(), context.mcpExecutionContext());
            return result == null ? "{}" : result.toString();
        };
    }

    /** Immutable message input; raw MCP content is never written to Ledger or Evidence. */
    public record McpMessageInput(String jsonMessage) implements ToolInput {
        public McpMessageInput {
            jsonMessage = Objects.requireNonNull(jsonMessage, "MCP message must not be null");
            if (jsonMessage.isBlank()) throw new IllegalArgumentException("MCP message must not be blank");
            if (!McpHttpTransport.isToolCallMessage(jsonMessage)) {
                throw new IllegalArgumentException("MCP tools/call message required");
            }
        }

        @Override
        public String toJson() {
            return "{\"mcpMessage\":\"" + escape(jsonMessage) + "\"}";
        }

        private static String escape(String value) {
            return value.replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\r", "\\r").replace("\n", "\\n");
        }
    }

    /** Stable outcome for the transport operation; response body is intentionally omitted. */
    public record McpResult(boolean success, String message) {
        public McpResult {
            message = Objects.requireNonNull(message, "MCP result message must not be null");
        }

        static McpResult success(String message) {
            return new McpResult(true, message);
        }

        static McpResult failure(String message) {
            return new McpResult(false, message);
        }
    }

    public record ExecutionResult(McpResult mcpResult,
                                  GovernedToolExecutor.ExecutionResult governance,
                                  String reasonCode,
                                  boolean evidenceGap) {
        public ExecutionResult {
            mcpResult = Objects.requireNonNull(mcpResult, "MCP result must not be null");
            reasonCode = Objects.requireNonNull(reasonCode, "MCP reason code must not be null");
        }

        public boolean success() {
            return !evidenceGap && mcpResult.success()
                    && governance != null && governance.success();
        }

        public boolean executed() {
            return governance != null && governance.executed();
        }

        public boolean duplicate() {
            return governance != null && governance.duplicate();
        }
    }

    /** Complete canonical evidence context required by this MCP leaf. */
    public record McpExecutionEvidenceContext(
            AdapterExecutionEvidenceRepository.RouteFact route,
            AdapterExecutionEvidenceRepository.ActionFact action,
            StableId resultId) {
        public McpExecutionEvidenceContext {
            route = Objects.requireNonNull(route, "MCP route evidence must not be null");
            action = Objects.requireNonNull(action, "MCP action evidence must not be null");
            resultId = Objects.requireNonNull(resultId, "MCP result evidence must not be null");
            if (!route.organizationId().equals(action.organizationId())
                    || !route.runId().equals(action.runId())
                    || !route.routeDecisionId().equals(action.routeDecisionId())
                    || !route.agentInstanceId().equals(action.agentInstanceId())) {
                throw new IllegalArgumentException("MCP evidence scope is inconsistent");
            }
        }

        boolean matches(ActionEnvelope envelope) {
            return envelope.tenantId() != null
                    && envelope.tenantId().equals(action.organizationId().value())
                    && envelope.runId() != null
                    && envelope.runId().equals(action.runId().value())
                    && envelope.actionId() != null
                    && envelope.actionId().equals(action.actionId().value())
                    && envelope.delegationId() != null
                    && envelope.delegationId().equals(action.delegationId().value())
                    && envelope.executorId() != null
                    && envelope.executorId().equals(route.executorId().value())
                    && envelope.policyDecisionId() != null
                    && envelope.policyDecisionId().equals(action.policyDecisionId().value())
                    && Objects.equals(envelope.approvalId(),
                    action.approvalId() == null ? null : action.approvalId().value())
                    && envelope.actionDigest().equals(action.actionDigest())
                    && envelope.agentId().equals(action.agentInstanceId().value());
        }
    }

    private final class McpHttpTool implements Tool<McpMessageInput> {
        @Override public String name() { return TOOL_NAME; }
        @Override public String description() { return "Governed MCP HTTP tools/call"; }
        @Override public String inputSchema() {
            return "{\"type\":\"object\",\"required\":[\"jsonMessage\"]}";
        }

        @Override
        public ToolOutput call(McpMessageInput input, ToolContext context) {
            try {
                if (context == null || context.governedExecutionToken() == null
                        || context.mcpExecutionContext() == null
                        || !context.governedExecutionToken().matches(
                        context.mcpExecutionContext().action())
                        || !context.governedExecutionToken().consume()) {
                    throw new McpTransportExecutionException();
                }
                return new McpToolOutput(McpResult.success(
                        sender.send(input.jsonMessage(), context)));
            } catch (Exception failure) {
                // A transport exception can occur after the remote side has
                // accepted the request; force IN_DOUBT instead of retrying.
                throw new McpTransportExecutionException();
            }
        }
    }

    private record McpToolOutput(McpResult result) implements ToolOutput {
        @Override public boolean success() { return result.success(); }
        @Override public String toText() { return result.message(); }
    }

    private static final class McpTransportExecutionException extends RuntimeException {
    }

    @FunctionalInterface
    private interface McpMessageSender {
        String send(String jsonMessage, ToolContext context) throws Exception;
    }
}
