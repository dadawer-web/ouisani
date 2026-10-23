package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.permission.PermissionChecker;

import java.util.Objects;

/**
 * Canonical request context for MCP capability discovery.
 *
 * <p>Discovery is read-only from the remote server's perspective, but it is
 * still an external boundary and must remain scoped to the Run that asked for
 * it.  No server, client, identity, or current-run value is inferred from a
 * registry or a global singleton.</p>
 */
public record McpDiscoveryExecutionContext(
        ActionEnvelope action,
        PermissionChecker permissionChecker,
        DelegationLeaseService.ActionContext delegationContext,
        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext) {

    public static final String DISCOVERY_TOOL_NAME = "mcp_list_tools";

    public McpDiscoveryExecutionContext {
        action = Objects.requireNonNull(action, "MCP discovery action must not be null");
        permissionChecker = Objects.requireNonNull(permissionChecker,
                "MCP discovery permission checker must not be null");
        delegationContext = Objects.requireNonNull(delegationContext,
                "MCP discovery delegation context must not be null");
        evidenceContext = Objects.requireNonNull(evidenceContext,
                "MCP discovery evidence context must not be null");
        if (!DISCOVERY_TOOL_NAME.equals(action.toolName())) {
            throw new IllegalArgumentException("MCP discovery action must bind mcp_list_tools");
        }
        if (action.target() == null || !action.target().endsWith("/tools/list")) {
            throw new IllegalArgumentException("MCP discovery action target must bind tools/list");
        }
        if (action.tenantId() == null || action.runId() == null
                || action.agentId() == null || action.delegationId() == null) {
            throw new IllegalArgumentException("MCP discovery action scope is incomplete");
        }
        if (!evidenceContext.matches(action)) {
            throw new IllegalArgumentException("MCP discovery evidence context does not match action");
        }
        if (!action.tenantId().equals(delegationContext.organizationId().value())
                || !action.runId().equals(delegationContext.runId().value())
                || !action.agentId().equals(delegationContext.agentInstanceId().value())
                || !action.delegationId().equals(delegationContext.delegationId().value())) {
            throw new IllegalArgumentException("MCP discovery delegation scope does not match action");
        }
        if (parseServerName(action.target()).isBlank()) {
            throw new IllegalArgumentException("MCP discovery server target is invalid");
        }
    }

    public String serverName() {
        return parseServerName(action.target());
    }

    private static String parseServerName(String target) {
        String prefix = "mcp://";
        if (!target.startsWith(prefix)) return "";
        String serverAndPath = target.substring(prefix.length());
        int separator = serverAndPath.indexOf('/');
        return separator > 0 ? serverAndPath.substring(0, separator) : "";
    }
}
