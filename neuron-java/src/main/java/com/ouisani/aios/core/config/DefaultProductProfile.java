package com.ouisani.aios.core.config;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Explicit default-product assembly policy.
 *
 * <p>The local/test/team profiles expose only read-only tools.  Mutation and
 * interactive/remote tools require an explicit governed composition root.
 * Research, remote,
 * browser, MCP, LSP, container and attack integrations are not assembled
 * unless the caller explicitly selects {@link RuntimeProfile#EXPERIMENTAL}.
 * This is a manifest, not a claim that every legacy source point has already
 * been migrated; the architecture inventory keeps those points visible.</p>
 */
public final class DefaultProductProfile {

    public enum Integration {
        MCP,
        REMOTE,
        BROWSER,
        RESEARCH,
        SNAPSHOT,
        MIGRATION,
        LSP,
        EXTERNAL_NETWORK
    }

    /**
     * The default product manifest contains only read-only or presentation
     * tools.  Mutation and process tools remain available to an explicit
     * experimental composition root, where a governed executor can bind them
     * to an ActionEnvelope.  Merely registering a fail-closed legacy tool is
     * not treated as default governance.
     */
    private static final Set<String> LOCAL_TOOLS = Set.of(
            "file_read", "grep", "glob", "provenance_query"
    );

    private static final Set<String> EXPERIMENTAL_TOOLS = Set.of(
            "bash", "file_read", "file_edit", "file_write", "grep", "glob",
            "web_fetch", "agent", "provenance_query", "send_message", "lsp",
            "config", "mcp", "structured_extract", "deterministic_extract",
            "web_scrape", "html_to_markdown", "content_pipeline", "human_response",
            "frontend", "handoff"
    );

    /**
     * The default-profile bypass allowlist is intentionally empty.  Legacy
     * source points remain in P0-04's global inventory and are not hidden by
     * this declaration.
     */
    private static final Set<String> DEFAULT_SIDE_EFFECT_BYPASSES = Set.of();

    private DefaultProductProfile() {
    }

    public static Set<String> toolsFor(RuntimeProfile profile) {
        RuntimeProfile selected = profile == null ? RuntimeProfile.LOCAL : profile;
        return selected == RuntimeProfile.EXPERIMENTAL ? EXPERIMENTAL_TOOLS : LOCAL_TOOLS;
    }

    public static Set<String> defaultSideEffectBypasses() {
        return DEFAULT_SIDE_EFFECT_BYPASSES;
    }

    public static boolean integrationEnabled(RuntimeProfile profile, Integration integration) {
        if (integration == null) return false;
        return profile == RuntimeProfile.EXPERIMENTAL;
    }

    public static Set<String> disabledDefaultIntegrations() {
        return Set.of(
                "mcp", "remote", "browser", "research", "snapshot", "migration",
                "lsp", "external-network", "docker", "slurm", "rpa", "attack"
        );
    }

    /** Stable copy for diagnostics/tests; no caller can mutate the manifest. */
    public static Set<String> copyOfTools(RuntimeProfile profile) {
        return Set.copyOf(new LinkedHashSet<>(toolsFor(profile)));
    }
}
