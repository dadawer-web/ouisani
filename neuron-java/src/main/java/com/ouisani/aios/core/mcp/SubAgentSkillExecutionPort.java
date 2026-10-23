package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.syscall.SyscallResponse;

import java.util.Map;

/**
 * Explicit execution boundary for a legacy {@code SubAgent} skill.
 *
 * <p>The port deliberately accepts no registry, current-run lookup, or
 * free-form transport.  A canonical workflow must inject a request-scoped
 * implementation; the compatibility default is a deterministic deny.</p>
 */
@FunctionalInterface
public interface SubAgentSkillExecutionPort {

    /** Execute one already-bound skill for the supplied canonical agent. */
    SyscallResponse execute(String agentId, String skillName, Map<String, Object> inputs);

    /** Fail-closed compatibility boundary for legacy constructors. */
    static SubAgentSkillExecutionPort failClosed() {
        return (agentId, skillName, inputs) ->
                SyscallResponse.fail("SUBAGENT_GOVERNANCE_CONTEXT_REQUIRED");
    }
}
