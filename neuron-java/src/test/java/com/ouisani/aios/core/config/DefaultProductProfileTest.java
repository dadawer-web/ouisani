package com.ouisani.aios.core.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultProductProfileTest {

    @Test
    void localTestAndTeamDoNotAssembleMutationOrProcessTools() {
        for (RuntimeProfile profile : new RuntimeProfile[]{
                RuntimeProfile.LOCAL, RuntimeProfile.TEST, RuntimeProfile.TEAM}) {
            var tools = DefaultProductProfile.toolsFor(profile);
            assertTrue(tools.contains("file_read"));
            assertFalse(tools.contains("file_write"));
            assertFalse(tools.contains("file_edit"));
            assertFalse(tools.contains("bash"));
            assertFalse(tools.contains("human_response"));
            assertFalse(tools.contains("frontend"));
            assertFalse(tools.contains("mcp"));
            assertFalse(tools.contains("web_fetch"));
            assertFalse(tools.contains("web_scrape"));
            assertFalse(tools.contains("agent"));
            assertFalse(tools.contains("lsp"));
        }
    }

    @Test
    void experimentalIntegrationsRequireExplicitOptIn() {
        assertFalse(DefaultProductProfile.integrationEnabled(
                RuntimeProfile.LOCAL, DefaultProductProfile.Integration.MCP));
        assertFalse(DefaultProductProfile.integrationEnabled(
                RuntimeProfile.TEAM, DefaultProductProfile.Integration.REMOTE));
        assertTrue(DefaultProductProfile.integrationEnabled(
                RuntimeProfile.EXPERIMENTAL, DefaultProductProfile.Integration.MCP));
        assertTrue(DefaultProductProfile.integrationEnabled(
                RuntimeProfile.EXPERIMENTAL, DefaultProductProfile.Integration.BROWSER));
        assertTrue(ToolRegistryNames.contains("mcp"));
    }

    @Test
    void defaultBypassAllowlistIsExplicitlyEmpty() {
        assertEquals(java.util.Set.of(), DefaultProductProfile.defaultSideEffectBypasses());
        assertFalse(DefaultProductProfile.disabledDefaultIntegrations().isEmpty());
    }

    private static final class ToolRegistryNames {
        private static boolean contains(String name) {
            return DefaultProductProfile.toolsFor(RuntimeProfile.EXPERIMENTAL).contains(name);
        }
    }
}
