package com.ouisani.aios.core.tool;

import com.ouisani.aios.core.action.ActionGate;
import com.ouisani.aios.core.action.GovernedToolExecutor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies QueryEngine resolves only its constructor-injected fixed ToolSet. */
class QueryEngineGovernedToolSetTest {

    private static Tool<ToolInput> tool(String name) {
        return new Tool<>() {
            @Override public String name() { return name; }
            @Override public String description() { return "fixed tool"; }
            @Override public String inputSchema() { return "{}"; }
            @Override public ToolOutput call(ToolInput input, ToolContext context) {
                return ToolOutput.ok("ok");
            }
            @Override public boolean readOnly() { return true; }
        };
    }

    @Test
    void missingToolReturnsStructuredFixedSetRefusal() {
        Tool<ToolInput> fixed = tool("local_only");
        QueryEngine engine = new QueryEngine(
                null, "agent-fixed", "/tmp", List.of(fixed),
                new GovernedToolExecutor(ActionGate.instance()));

        QueryEngine.ToolResolution found = engine.resolveToolForExecution("local_only");
        QueryEngine.ToolResolution missing = engine.resolveToolForExecution("file_read");

        assertTrue(found.found());
        assertSame(fixed, found.tool());
        assertFalse(missing.found());
        assertEquals("tool_not_in_fixed_tool_set", missing.errorCode());
        assertTrue(missing.message().contains("file_read"));
    }
}
