package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.permission.PermissionChecker;

import java.util.Objects;

/**
 * Explicit canonical context for legacy MCP tool callers.
 *
 * <p>The regular Tool API only passes a {@code ToolContext} to {@code call},
 * so a legacy MCP caller must carry the already-resolved action facts here.
 * The default MCP tool constructors supply no such context and are therefore
 * fail-closed.  No value is derived from a registry, display name,
 * or current-run global.</p>
 */
public record McpToolExecutionContext(
        ActionEnvelope action,
        PermissionChecker permissionChecker,
        DelegationLeaseService.ActionContext delegationContext,
        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext) {

    public McpToolExecutionContext {
        action = Objects.requireNonNull(action, "MCP action envelope must not be null");
        permissionChecker = Objects.requireNonNull(permissionChecker,
                "MCP permission checker must not be null");
        delegationContext = Objects.requireNonNull(delegationContext,
                "MCP delegation context must not be null");
        evidenceContext = Objects.requireNonNull(evidenceContext,
                "MCP evidence context must not be null");
        if (!GovernedMcpHttpTransport.TOOL_NAME.equals(action.toolName())) {
            throw new IllegalArgumentException("MCP action must bind governed transport tool");
        }
    }
}
