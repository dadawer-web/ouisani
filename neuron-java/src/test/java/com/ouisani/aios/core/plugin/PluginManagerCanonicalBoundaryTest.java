package com.ouisani.aios.core.plugin;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import com.ouisani.aios.core.controlplane.application.AdapterExecutionEvidenceRepository;
import com.ouisani.aios.core.controlplane.application.DelegationLeaseService;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.delegation.DelegationResourceScope;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.mcp.GovernedMcpHttpTransport;
import com.ouisani.aios.core.mcp.McpClientRegistry;
import com.ouisani.aios.core.mcp.McpDiscoveryExecutionContext;
import com.ouisani.aios.core.permission.PermissionChecker;
import com.ouisani.aios.core.permission.PermissionDecision;
import com.ouisani.aios.core.tool.Tool;
import com.ouisani.aios.core.tool.ToolContext;
import com.ouisani.aios.core.tool.ToolInput;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PluginManagerCanonicalBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-09-05T00:30:00Z");

    @Test
    void legacySyncFailsClosedBeforeReadingRegistry() {
        McpClientRegistry registry = new McpClientRegistry(false) {
            @Override
            public boolean hasServer(String serverName) {
                throw new AssertionError("legacy PluginManager sync must not inspect the registry");
            }

            @Override
            public Set<String> serverNames() {
                throw new AssertionError("legacy PluginManager sync must not enumerate the registry");
            }
        };
        PluginManager manager = new PluginManager(registry);

        manager.syncMcpTools("legacy-plugin-server");
        manager.syncAllMcpTools();

        assertFalse(manager.availableTools().contains("mcp.legacy-plugin-server.safe_tool"));
    }

    @Test
    void canonicalSyncDelegatesBoundedDiscoveryAndOnlyProjectsMetadata() {
        AtomicInteger discoveryCalls = new AtomicInteger();
        McpClientRegistry registry = new McpClientRegistry(false) {
            @Override
            public boolean hasServer(String serverName) {
                return "plugin-server".equals(serverName);
            }

            @Override
            public Object listToolsGoverned(String serverName,
                                             McpDiscoveryExecutionContext context) {
                discoveryCalls.incrementAndGet();
                return Map.of("tools", List.of(Map.of(
                        "name", "safe_tool",
                        "description", "bounded discovery fixture",
                        "inputSchema", Map.of("type", "object"))));
            }
        };
        PluginManager manager = new PluginManager(registry);

        manager.syncMcpTools("plugin-server", discoveryContext("plugin-server"));

        assertEquals(1, discoveryCalls.get());
        ToolDefinition definition = manager.getToolDefinition("mcp.plugin-server.safe_tool");
        assertNotNull(definition);
        assertEquals(ToolDefinition.ToolType.MCP, definition.type());
        assertEquals("mcp:plugin-server", definition.source());
        manager.unregisterToolDefinition(definition.name());
    }

    private static McpDiscoveryExecutionContext discoveryContext(String serverName) {
        StableId org = new StableId("org-plugin-sync");
        StableId run = new StableId("run-plugin-sync");
        StableId node = new StableId("node-plugin-sync");
        StableId parent = new StableId("instance-plugin-sync-parent");
        StableId child = new StableId("instance-plugin-sync-child");
        StableId agent = new StableId("instance-plugin-sync-agent");
        StableId delegation = new StableId("delegation-plugin-sync");
        StableId route = new StableId("route-plugin-sync");
        StableId actionId = new StableId("action-plugin-sync");
        StableId policyDecision = new StableId("policy-plugin-sync");
        StableId result = new StableId("result-plugin-sync");
        StableId space = new StableId("space-plugin-sync");
        StableId executor = new StableId("executor-plugin-sync");
        StableId profile = new StableId("profile-plugin-sync");
        StableId assignment = new StableId("assignment-plugin-sync");
        StableId policyLease = new StableId("policy-lease-plugin-sync");
        DelegationResourceScope scope = new DelegationResourceScope(
                new ResourceSpaceRef(space), Set.of("mcp.discovery"));
        ActionEnvelope action = ActionEnvelope.forTool(
                org.value(), "workflow-plugin-sync", run.value(), "trace-plugin-sync",
                agent.value(), child.value(), delegation.value(), node.value(), 1,
                McpDiscoveryExecutionContext.DISCOVERY_TOOL_NAME, "read",
                "mcp://" + serverName + "/tools/list", "{\"serverName\":\"" + serverName + "\"}",
                actionId.value(), "idempotency-plugin-sync", executor.value(),
                policyDecision.value(), null);
        AdapterExecutionEvidenceRepository.RouteFact routeFact =
                new AdapterExecutionEvidenceRepository.RouteFact(
                        route, org, run, node, profile, agent, executor, assignment,
                        policyLease, new StableId("policy-set-plugin-sync"), 1, space,
                        "rules-v1", action.traceId(), NOW);
        AdapterExecutionEvidenceRepository.ActionFact actionFact =
                new AdapterExecutionEvidenceRepository.ActionFact(
                        actionId, org, run, node, route, delegation, policyDecision, null,
                        agent, "mcp.discovery", "tools.list", action.actionDigest(),
                        "server name only", NOW);
        GovernedMcpHttpTransport.McpExecutionEvidenceContext evidence =
                new GovernedMcpHttpTransport.McpExecutionEvidenceContext(
                        routeFact, actionFact, result);
        DelegationLeaseService.ActionContext delegationContext =
                new DelegationLeaseService.ActionContext(
                        org, run, agent, delegation, "mcp.discovery", scope);
        PermissionChecker checker = new PermissionChecker() {
            @Override
            public <I extends ToolInput> PermissionDecision checkPermission(
                    Tool<I> tool, I input, ToolContext context) {
                return PermissionDecision.allow("discovery fixture", "test-policy");
            }
        };
        return new McpDiscoveryExecutionContext(
                action, checker, delegationContext, evidence);
    }
}
