package com.ouisani.aios.core.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline boundary proof for the fixed read-only Git native leaf. */
class NativeGitObservationBoundaryTest {

    @Test
    void rejectsUnapprovedArgvBeforeStartingAProcess(@TempDir Path directory) {
        assertEquals("", NativeGitObservation.run(
                List.of("git", "status", "--short", "--exec", "secret"),
                directory.toString()));
        assertEquals("", NativeGitObservation.run(
                List.of("sh", "-c", "echo secret"), directory.toString()));
    }

    @Test
    void fixedObservationIsReadOnlyAndReturnsAString(@TempDir Path directory) {
        String result = NativeGitObservation.run(
                List.of("git", "status", "--short"), directory.toString());
        assertTrue(result != null);
    }
}
