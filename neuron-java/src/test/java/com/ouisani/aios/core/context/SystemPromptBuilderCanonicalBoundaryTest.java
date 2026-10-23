package com.ouisani.aios.core.context;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The prompt context may observe Git, but it must not become a general
 * command-execution path.  The injected observer keeps this test offline and
 * proves the production code supplies only fixed read-only Git argv forms.
 */
class SystemPromptBuilderCanonicalBoundaryTest {

    @Test
    void promptUsesOnlyFixedReadOnlyGitCommands(@org.junit.jupiter.api.io.TempDir Path directory) {
        List<List<String>> commands = new ArrayList<>();

        String prompt = SystemPromptBuilder.build(directory.toString(), "fixture", (command, workingDir) -> {
            commands.add(List.copyOf(command));
            return switch (command.get(1)) {
                case "branch" -> "main";
                case "status" -> " M fixture.txt";
                case "log" -> "abc123 fixture commit";
                default -> throw new AssertionError("unexpected Git command: " + command);
            };
        });

        assertEquals(List.of(
                List.of("git", "branch", "--show-current"),
                List.of("git", "status", "--short"),
                List.of("git", "log", "--oneline", "-5")), commands);
        assertTrue(prompt.contains("main"));
        assertTrue(prompt.contains("fixture commit"));
        assertFalse(prompt.contains("bash -c"));
    }

    @Test
    void observerFailureDoesNotAbortPromptConstruction(@org.junit.jupiter.api.io.TempDir Path directory) {
        String prompt = SystemPromptBuilder.build(directory.toString(), "fixture",
                (command, workingDir) -> { throw new IllegalStateException("must stay internal"); });

        assertTrue(prompt.contains("# AIOS Agent"));
        assertFalse(prompt.contains("## Git Status\n```\n\n```"));
    }

    @Test
    void observerIsRequiredForTheInjectedBuildOverload() {
        assertThrows(NullPointerException.class,
                () -> SystemPromptBuilder.build(".", "fixture", null));
    }

    @Test
    void productionBuilderDelegatesNativeObservationToASeparateLeaf(@org.junit.jupiter.api.io.TempDir Path directory)
            throws Exception {
        String source = java.nio.file.Files.readString(Path.of(
                "src", "main", "java", "com", "ouisani", "aios", "core", "context",
                "SystemPromptBuilder.java"));
        assertTrue(source.contains("NativeGitObservation::run"));
        assertFalse(source.contains("new ProcessBuilder"));
    }
}
