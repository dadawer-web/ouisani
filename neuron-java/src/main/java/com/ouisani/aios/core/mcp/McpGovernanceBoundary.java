package com.ouisani.aios.core.mcp;

/**
 * Evidence-backed boundary for one MCP capability.
 *
 * <p>This is deliberately a closed enum.  An MCP server cannot promote
 * itself by returning an arbitrary governance string.  The gateway derives
 * the effective level from this boundary and from the host-side conformance
 * checks.</p>
 */
public enum McpGovernanceBoundary {
    /** The capability has a verified read-only contract. */
    VERIFIED_READ_ONLY,
    /** The request crosses Neuron's ActionGate and Action Ledger only. */
    NEURON_ACTION_GATE,
    /** The server may perform effects which Neuron cannot individually inspect. */
    SERVER_SIDE_EFFECTS_UNINTERCEPTED,
    /** The boundary has not passed enough checks to make a stronger claim. */
    UNKNOWN
}
