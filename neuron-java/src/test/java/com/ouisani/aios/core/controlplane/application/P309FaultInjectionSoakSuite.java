package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Explicit 24-hour soak entry point.  The class name intentionally does not
 * end in {@code Test}; ordinary Maven test discovery never runs this suite.
 */
class P309FaultInjectionSoakSuite {

    @TempDir
    Path tempDir;

    @Test
    void runConfiguredSoak() {
        String mode = System.getProperty("p3.09.mode", "not-set");
        assertEquals("soak", mode,
                "run this class only with -Pp3-09-soak");
        long seconds = Long.parseLong(System.getProperty("p3.09.duration.seconds", "86400"));
        assertTrue(seconds >= 86_400, "the explicit soak must be at least 24 hours");
        P309FaultInjectionScenarioRunner.Report report =
                P309FaultInjectionScenarioRunner.runForDuration(tempDir, Duration.ofSeconds(seconds));
        System.out.println("P3-09 24-hour soak report: " + report);
        assertTrue(report.targetsMet(), report.toString());
    }
}
