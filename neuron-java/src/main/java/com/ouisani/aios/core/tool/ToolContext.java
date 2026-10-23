package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.sandbox.BackendBase;
import com.ouisani.aios.core.sandbox.LocalBackend;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.mcp.McpToolExecutionContext;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 工具执行上下文 — 在工具执行期间提供对 AIOS 内核服务的访问。
 * <p>
 * 对标 Claude Code 的 ToolUseContext，但映射到 AIOS 的 SDK 体系。
 * <p>
 * OS 类比：相当于内核栈帧 — 保存当前系统调用的上下文信息。
 *
 * @param agentId  调用该工具的 Agent ID
 * @param sdk      工具层 SDK 契约（{@link ToolSdk}），用于 LLM 调用与文件写入
 * @param workingDir 当前工作目录
 * @param backend  执行后端（{@link BackendBase}）；{@code null} 时通过 {@link #backend()} 懒加载 {@link LocalBackend#instance()}
 * @param tenantId 调用者归属租户 ID；用于 {@link com.ouisani.aios.core.permission.PermissionChecker}
 *                 的显式跨租户所有权校验（{@code caller.tenantId == target.ownerTenantId}）。
 *                 {@code null} 表示 legacy 调用者（未声明租户），所有权校验对 null 一律 skip 以保持向后兼容。
 */
public record ToolContext(
        String agentId,
        ToolSdk sdk,
        String workingDir,
        BackendBase backend,
        String tenantId,
        String teamId,
        String userId,
        Set<String> roles,
        ToolMessageContext messageContext,
        McpToolExecutionContext mcpExecutionContext,
        GovernedExecutionToken governedExecutionToken
) {
    public ToolContext {
        teamId = clean(teamId);
        userId = clean(userId);
        roles = normalizeRoles(roles);
    }

    /**
     * 向后兼容的 3 参构造器 — 不指定后端，{@link #backend()} 访问时懒加载 {@link LocalBackend#instance()}。
     * <p>
     * 现有 32+ 个调用点（{@code new ToolContext(agentId, sdk, workingDir)}）零改动继续工作，
     * 默认路由到 LocalBackend；未来容器化执行时由 QueryEngine 注入 DockerBackend/E2BBackend。
     * {@code tenantId} 默认 null（legacy，不参与租户所有权校验）。
     */
    public ToolContext(String agentId, ToolSdk sdk, String workingDir) {
        this(agentId, sdk, workingDir, null, null, null, null, Set.of(), null, null, null);
    }

    /**
     * 向后兼容的 4 参构造器 — 承接现有 4 参调用点，{@code tenantId} 默认 null（legacy）。
     */
    public ToolContext(String agentId, ToolSdk sdk, String workingDir, BackendBase backend) {
        this(agentId, sdk, workingDir, backend, null, null, null, Set.of(), null, null, null);
    }

    /** Source-compatible tenant-aware constructor. */
    public ToolContext(String agentId, ToolSdk sdk, String workingDir,
                       BackendBase backend, String tenantId) {
        this(agentId, sdk, workingDir, backend, tenantId, null, null, Set.of(), null, null, null);
    }

    /** Tenant/team-aware constructor for asset ACL resolution. */
    public ToolContext(String agentId, ToolSdk sdk, String workingDir,
                       BackendBase backend, String tenantId, String teamId) {
        this(agentId, sdk, workingDir, backend, tenantId, teamId, null, Set.of(), null, null, null);
    }

    /** Source-compatible constructor for callers that provide every legacy field. */
    public ToolContext(String agentId, ToolSdk sdk, String workingDir,
                       BackendBase backend, String tenantId, String teamId,
                       String userId, Set<String> roles,
                       ToolMessageContext messageContext,
                       McpToolExecutionContext mcpExecutionContext) {
        this(agentId, sdk, workingDir, backend, tenantId, teamId, userId, roles,
                messageContext, mcpExecutionContext, null);
    }

    /**
     * Create an equivalent context with an explicitly bound backend.  The
     * action facade uses this to bind a governed VFS backend without changing
     * the legacy constructor surface.
     */
    public ToolContext withBackend(BackendBase replacement) {
        return new ToolContext(agentId, sdk, workingDir, replacement,
                tenantId, teamId, userId, roles, messageContext, mcpExecutionContext,
                governedExecutionToken);
    }

    /** Bind an explicit canonical message context without changing the other tool scope. */
    public ToolContext withMessageContext(ToolMessageContext replacement) {
        return new ToolContext(agentId, sdk, workingDir, backend,
                tenantId, teamId, userId, roles, replacement, mcpExecutionContext,
                governedExecutionToken);
    }

    /** Bind the canonical MCP caller context without changing the existing tool scope. */
    public ToolContext withMcpExecutionContext(McpToolExecutionContext replacement) {
        return new ToolContext(agentId, sdk, workingDir, backend,
                tenantId, teamId, userId, roles, messageContext, replacement,
                governedExecutionToken);
    }

    /** Binds the opaque marker created by {@code GovernedToolExecutor}. */
    public ToolContext withGovernedExecutionToken(GovernedExecutionToken replacement) {
        return new ToolContext(agentId, sdk, workingDir, backend,
                tenantId, teamId, userId, roles, messageContext, mcpExecutionContext,
                replacement);
    }

    /**
     * backend 访问器 — 懒加载 LocalBackend 单例。
     * <p>
     * 覆盖 record 自动生成的 accessor，使 {@code new ToolContext(a, s, w).backend()}
     * 返回非 null 的 {@link LocalBackend#instance()}，避免 NPE 并实现「工具代码不感知后端类型」。
     */
    @Override
    public BackendBase backend() {
        BackendBase b = this.backend;
        return b == null ? LocalBackend.instance() : b;
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Set<String> normalizeRoles(Set<String> values) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    normalized.add(value.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return Set.copyOf(normalized);
    }
}
