package com.ouisani.aios.architecture;

import com.ouisani.aios.core.config.DefaultProductProfile;
import com.ouisani.aios.core.config.RuntimeProfile;
import com.ouisani.aios.core.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-11-D fence for the default product composition root.
 *
 * <p>The global P0-04 inventory remains intentionally non-empty.  This test
 * checks the narrower product invariant: local/test/team do not assemble
 * legacy mutation, process, remote, browser, MCP, snapshot, migration or
 * external-network surfaces.  The separate {@link SideEffectArchitectureTest}
 * still detects a newly introduced direct leaf anywhere in source.</p>
 */
class DefaultProfileSideEffectArchitectureTest {

    private static final Set<String> DEFAULT_DANGEROUS_TOOLS = Set.of(
            "bash", "file_edit", "file_write", "send_message", "web_fetch",
            "web_scrape", "agent", "lsp", "mcp", "handoff", "human_response",
            "frontend");

    @Test
    void defaultCompositionHasNoUnaccountedSideEffectBypass() {
        System.out.println("P0-11-D default-profile side-effect bypass count: "
                + DefaultProductProfile.defaultSideEffectBypasses().size());
        assertTrue(DefaultProductProfile.defaultSideEffectBypasses().isEmpty(),
                "default profile bypasses must be migrated or not assembled");
        for (RuntimeProfile profile : new RuntimeProfile[]{
                RuntimeProfile.LOCAL, RuntimeProfile.TEST, RuntimeProfile.TEAM}) {
            Set<String> tools = ToolRegistry.builtinToolNames(profile);
            assertTrue(tools.stream().noneMatch(DEFAULT_DANGEROUS_TOOLS::contains),
                    () -> "dangerous tool assembled for " + profile + ": " + tools);
            for (DefaultProductProfile.Integration integration
                    : EnumSet.allOf(DefaultProductProfile.Integration.class)) {
                assertFalse(DefaultProductProfile.integrationEnabled(profile, integration),
                        () -> "default profile assembled " + integration);
            }
        }
    }

    @Test
    void compositionRootsKeepLegacySideEffectsBehindExplicitExperimentalGates() throws Exception {
        String server = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/network/SyscallServer.java"));
        String gateway = Files.readString(Path.of("src/main/java/com/ouisani/aios/core/network/AppGateway.java"));
        String shell = Files.readString(Path.of("src/main/java/com/ouisani/aios/user/cli/AiosShell.java"));

        assertTrue(server.contains("AppGateway.attachTo(app, runtimeProfile,"));
        assertFalse(server.contains("AppGateway.attachTo(app);"));
        assertTrue(server.contains("DefaultProductProfile.Integration.MCP"));
        assertTrue(server.contains("DefaultProductProfile.Integration.REMOTE"));
        assertTrue(server.contains("DefaultProductProfile.Integration.BROWSER"));
        assertTrue(gateway.contains("if (profile != RuntimeProfile.EXPERIMENTAL)"));
        assertTrue(gateway.contains("attachTo(app, RuntimeProfile.LOCAL)"),
                "the source-compatible gateway overload must be local by default");
        assertTrue(gateway.contains("attachExperimentalTo"),
                "experimental legacy routes require an explicit opt-in");
        assertTrue(gateway.contains("ControlPlaneWorkflowRequestParser"));
        assertFalse(gateway.contains("WorkflowEngine.getInstance()"));
        assertFalse(gateway.contains("executeDag("));
        assertTrue(shell.contains("experimentalProfile ? new McpServer() : null"));
        assertTrue(shell.contains("boolean dotenvCompat = experimentalProfile"),
                "dotenv must be behind an explicit compatibility switch");
        assertTrue(shell.contains("? loadDotEnv(Path.of(AiosPaths.envFile()))"),
                "dotenv compatibility must be the only path that reads the file");
    }
}
