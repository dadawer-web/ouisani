package com.ouisani.aios.core.context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The one native-process leaf used by the prompt's read-only Git observer.
 *
 * <p>This is deliberately not a general command runner.  Only the three
 * fixed argv forms used for context observation are accepted; callers cannot
 * turn the working directory or a prompt value into executable arguments.</p>
 */
final class NativeGitObservation {

    private NativeGitObservation() {}

    static String run(List<String> command, String workingDir) {
        if (!isAllowed(command) || workingDir == null || workingDir.isBlank()) return "";
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(new java.io.File(workingDir));
            builder.redirectErrorStream(true);
            process = builder.start();

            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }
            process.waitFor(5, TimeUnit.SECONDS);
            return output.toString().trim();
        } catch (Exception ignored) {
            return "";
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }

    private static boolean isAllowed(List<String> command) {
        return List.of("git", "branch", "--show-current").equals(command)
                || List.of("git", "status", "--short").equals(command)
                || List.of("git", "log", "--oneline", "-5").equals(command);
    }
}
