package com.ouisani.aios.core.tool;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ephemeral compatibility projection of dynamically discovered MCP tools.
 *
 * <p>This object is deliberately not a permission source, an execution
 * ledger, or a durable fact store.  A governed discovery/execution boundary
 * remains authoritative; this projection only tracks which fixed
 * {@link DynamicMcpTool} instances are currently exposed to legacy tool
 * assembly.  Replacing or removing a server replaces the complete snapshot,
 * so stale tools cannot survive a connection lifecycle change.</p>
 */
public final class DynamicMcpToolProjection {

    private final Map<String, Map<String, DynamicMcpTool>> byServer = new ConcurrentHashMap<>();

    /** Replace one server's complete projection and return the old snapshot. */
    public synchronized Map<String, DynamicMcpTool> replace(
            String serverName, Collection<DynamicMcpTool> tools) {
        validateServerName(serverName);
        Objects.requireNonNull(tools, "tools must not be null");

        Map<String, DynamicMcpTool> replacement = new LinkedHashMap<>();
        for (DynamicMcpTool tool : tools) {
            Objects.requireNonNull(tool, "projected MCP tool must not be null");
            if (!serverName.equals(tool.serverName())) {
                throw new IllegalArgumentException("MCP projection server mismatch");
            }
            DynamicMcpTool previous = replacement.put(tool.name(), tool);
            if (previous != null) {
                throw new IllegalArgumentException("duplicate MCP projected tool: " + tool.name());
            }
        }

        Map<String, DynamicMcpTool> old = byServer.put(serverName, Map.copyOf(replacement));
        return old == null ? Map.of() : old;
    }

    /** Remove one server's projection and return the removed snapshot. */
    public synchronized Map<String, DynamicMcpTool> remove(String serverName) {
        if (serverName == null || serverName.isBlank()) return Map.of();
        Map<String, DynamicMcpTool> removed = byServer.remove(serverName);
        return removed == null ? Map.of() : removed;
    }

    /** Return the projected tool names for one server. */
    public synchronized Set<String> toolNames(String serverName) {
        Map<String, DynamicMcpTool> tools = byServer.get(serverName);
        return tools == null ? Set.of() : Set.copyOf(tools.keySet());
    }

    /** Return all servers currently represented by this compatibility projection. */
    public synchronized Set<String> servers() {
        return Set.copyOf(byServer.keySet());
    }

    /** Return an immutable server/tool snapshot for diagnostics and tests. */
    public synchronized Map<String, Map<String, DynamicMcpTool>> snapshot() {
        Map<String, Map<String, DynamicMcpTool>> copy = new LinkedHashMap<>();
        byServer.forEach((server, tools) -> copy.put(server, Map.copyOf(tools)));
        return Map.copyOf(copy);
    }

    private static void validateServerName(String serverName) {
        if (serverName == null || serverName.isBlank()) {
            throw new IllegalArgumentException("MCP projection server name is invalid");
        }
    }
}
