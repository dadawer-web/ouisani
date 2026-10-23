package com.ouisani.aios.user.bin;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fail-closed boundary tests for the legacy application shell entrypoint. */
class AiosAppManagerCanonicalBoundaryTest {

    @Test
    void sourceCompatibleBoundaryDeniesWithoutCanonicalContext() {
        AppExecutionBoundary.Request request =
                new AppExecutionBoundary.Request("agent-app", "python3 task.py", "C:\\tmp\\app");
        AppExecutionBoundary.ExecutionResult preflight = AppExecutionBoundary.deny().preflight(request);
        AppExecutionBoundary.ExecutionResult result = AppExecutionBoundary.deny().execute(request);

        assertFalse(preflight.success());
        assertEquals("APP_CANONICAL_EXECUTION_REQUIRED", preflight.reasonCode());
        assertFalse(result.success());
        assertEquals("APP_CANONICAL_EXECUTION_REQUIRED", result.reasonCode());
        assertEquals("", result.output());
    }

    @Test
    void managerDoesNotInstantiateOrCallBashDirectly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/bin/AiosAppManager.java"),
                StandardCharsets.UTF_8);
        String body = methodBody(source, "protected void onStart()");

        assertTrue(body.contains("executionBoundary.preflight"));
        assertTrue(body.contains("executionBoundary.execute"));
        assertTrue(body.indexOf("executionBoundary.preflight") < body.indexOf("flushVfsToPhysicalWorkspace"));
        assertFalse(body.contains("new com.ouisani.aios.core.tool.BashTool"));
        assertFalse(body.contains("bashTool.call"));
        assertFalse(body.contains("new com.ouisani.aios.core.tool.ToolContext"));
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "exact GenericAppAgent onStart signature must remain present");
        int opening = source.indexOf('{', start);
        assertTrue(opening >= 0, "onStart body must open");
        int depth = 0;
        for (int index = opening; index < source.length(); index++) {
            char value = source.charAt(index);
            if (value == '{') depth++;
            if (value == '}' && --depth == 0) return source.substring(start, index + 1);
        }
        throw new AssertionError("onStart body is not balanced");
    }
}
