package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Short deterministic CI gate for the P3-09 failure boundaries. */
class P309FaultInjectionShortTest {

    @TempDir
    Path tempDir;

    @Test
    void allFaultBoundariesRemainFailClosedAndDurable() {
        int iterations = Integer.getInteger("p3.09.short.iterations", 20);
        P309FaultInjectionScenarioRunner.Report report =
                P309FaultInjectionScenarioRunner.runShort(tempDir, iterations);
        System.out.println("P3-09 short report: " + report);
        assertEquals(iterations, report.iterations());
        assertEquals(12, report.covered().size());
        assertEquals(iterations * 12, report.safeBoundarySuccesses());
        assertTrue(report.safeBoundaryRate() >= 0.95d, report.toString());
        assertEquals(0, report.duplicateSideEffects(), report.toString());
        assertEquals(0, report.oldAuthorizationReuse(), report.toString());
        assertEquals(0, report.lostFacts(), report.toString());
        assertEquals(0, report.permanentRunning(), report.toString());
        assertEquals(0, report.rateLimitSelfHealingCalls(), report.toString());
        assertEquals(0, report.replacementEvidenceIncomplete(), report.toString());
        assertTrue(report.targetsMet(), report.toString());
    }
}
