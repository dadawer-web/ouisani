package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ouisani.aios.core.syscall.SyscallResponse;
import com.ouisani.aios.core.tool.McpTool;
import com.ouisani.aios.core.tool.ToolContext;

import java.util.Map;
import java.util.Objects;

/**
 * Governed MCP implementation of the legacy SubAgent skill port.
 *
 * <p>The server-to-facade map and the action/delegation/evidence context are
 * fixed when this instance is created.  The executor never consults
 * {@code McpClientRegistry}, a global current Run, or a display name.  The
 * actual MCP request is made only by {@link GovernedMcpHttpTransport}, which
 * owns ActionGate, the durable Action Ledger, and Evidence write-back.</p>
 *
 * <p>This slice intentionally accepts the canonical skill form
 * {@code mcp.&lt;server&gt;.&lt;tool&gt;}.  Other legacy skill implementations must
 * provide their own governed port rather than being silently routed here.</p>
 */
public final class GovernedSubAgentSkillExecutor implements SubAgentSkillExecutionPort {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, GovernedMcpHttpTransport> governedTransports;
    private final McpToolExecutionContext executionContext;
    private final ToolContext toolContext;

    /** Creates a request-scoped executor with a minimal, identity-bound context. */
    public GovernedSubAgentSkillExecutor(
            Map<String, GovernedMcpHttpTransport> governedTransports,
            McpToolExecutionContext executionContext) {
        this(governedTransports, executionContext,
                new ToolContext(executionContext == null ? null
                        : executionContext.action().agentId(), null, ""));
    }

    /** Creates a request-scoped executor with an explicitly scoped ToolContext. */
    public GovernedSubAgentSkillExecutor(
            Map<String, GovernedMcpHttpTransport> governedTransports,
            McpToolExecutionContext executionContext,
            ToolContext toolContext) {
        if (governedTransports == null) {
            throw new IllegalArgumentException("SUBAGENT_GOVERNED_TRANSPORTS_REQUIRED");
        }
        this.governedTransports = Map.copyOf(governedTransports);
        this.governedTransports.forEach((server, facade) -> {
            if (server == null || server.isBlank() || facade == null) {
                throw new IllegalArgumentException("SUBAGENT_GOVERNED_TRANSPORT_BINDING_INVALID");
            }
            String fixedServer = facade.boundServerName();
            if (fixedServer != null && !server.equals(fixedServer)) {
                throw new IllegalArgumentException("SUBAGENT_GOVERNED_SERVER_BINDING_MISMATCH");
            }
        });
        this.executionContext = Objects.requireNonNull(executionContext,
                "SUBAGENT_CANONICAL_CONTEXT_REQUIRED");
        this.toolContext = Objects.requireNonNull(toolContext,
                "SUBAGENT_TOOL_CONTEXT_REQUIRED");
        if (toolContext.agentId() == null
                || !toolContext.agentId().equals(executionContext.action().agentId())) {
            throw new IllegalArgumentException("SUBAGENT_TOOL_CONTEXT_IDENTITY_MISMATCH");
        }
    }

    @Override
    public SyscallResponse execute(String agentId, String skillName,
                                   Map<String, Object> inputs) {
        if (agentId == null || !agentId.equals(executionContext.action().agentId())) {
            return SyscallResponse.fail("SUBAGENT_CANONICAL_IDENTITY_MISMATCH");
        }
        ParsedSkill skill = parse(skillName);
        if (skill == null) {
            return SyscallResponse.fail("SUBAGENT_MCP_SKILL_REQUIRED");
        }
        GovernedMcpHttpTransport governed = governedTransports.get(skill.server());
        if (governed == null) {
            return SyscallResponse.fail("SUBAGENT_GOVERNED_SERVER_NOT_BOUND");
        }
        String expectedTarget = "mcp://" + skill.server() + "/" + skill.tool();
        if (!expectedTarget.equals(executionContext.action().target())) {
            return SyscallResponse.fail("SUBAGENT_CANONICAL_TARGET_MISMATCH");
        }

        try {
            String arguments = MAPPER.writeValueAsString(inputs == null ? Map.of() : inputs);
            McpTool.Input input = new McpTool.Input(skill.server(), skill.tool(), arguments);
            String message = McpTool.toJsonRpcMessage(
                    input, executionContext.action().actionId());
            GovernedMcpHttpTransport.ExecutionResult result = governed.execute(
                    executionContext.action(), message, toolContext,
                    executionContext.permissionChecker(), executionContext.delegationContext(),
                    executionContext.evidenceContext());
            if (result == null) {
                return SyscallResponse.pendingUnknown("SUBAGENT_GOVERNANCE_RESULT_MISSING");
            }
            if (result.success()) {
                return SyscallResponse.ok(result.mcpResult().message());
            }
            // A real leaf was entered but the result/evidence boundary did not
            // settle.  Never turn that into an ordinary retryable failure.
            if (result.executed() && !result.duplicate()) {
                return SyscallResponse.pendingUnknown("SUBAGENT_ACTION_IN_DOUBT");
            }
            return SyscallResponse.fail("SUBAGENT_MCP_CALL_REJECTED:" + safeCode(result.reasonCode()));
        } catch (Exception failure) {
            // Do not expose arguments, response bodies, or exception text.
            return SyscallResponse.fail("SUBAGENT_MCP_CALL_REJECTED");
        }
    }

    private static ParsedSkill parse(String skillName) {
        if (skillName == null || !skillName.startsWith("mcp.")) return null;
        String qualified = skillName.substring("mcp.".length());
        int separator = qualified.indexOf('.');
        if (separator <= 0 || separator == qualified.length() - 1
                || qualified.indexOf('.', separator + 1) >= 0) {
            return null;
        }
        String server = qualified.substring(0, separator);
        String tool = qualified.substring(separator + 1);
        if (server.isBlank() || tool.isBlank()
                || !server.equals(server.trim()) || !tool.equals(tool.trim())) {
            return null;
        }
        return new ParsedSkill(server, tool);
    }

    private static String safeCode(String value) {
        return value != null && value.matches("[A-Za-z0-9_:-]{1,128}")
                ? value : "mcp_execution_rejected";
    }

    private record ParsedSkill(String server, String tool) {}
}
