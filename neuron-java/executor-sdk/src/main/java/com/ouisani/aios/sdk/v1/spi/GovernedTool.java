package com.ouisani.aios.sdk.v1.spi;

/**
 * Tool extension point. The host owns the only invocation path and must route it through
 * its GovernedToolExecutor; this interface does not authorize or bypass that host boundary.
 */
public interface GovernedTool {
    ToolDescriptor describe();

    ToolResult execute(ToolRequest request);
}
