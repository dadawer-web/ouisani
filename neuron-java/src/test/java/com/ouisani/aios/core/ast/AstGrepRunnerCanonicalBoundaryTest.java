package com.ouisani.aios.core.ast;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline boundary tests for the ast-grep availability Process leaf. */
class AstGrepRunnerCanonicalBoundaryTest {

    @Test
    void availabilityUsesOnlyTheFixedVersionCommand() {
        AtomicReference<List<String>> command = new AtomicReference<>();

        assertTrue(AstGrepRunner.isAvailable(argv -> {
            command.set(argv);
            return new FinishedProcess("sg 0.1.0", 0);
        }));

        assertEquals(List.of("sg", "--version"), command.get());
    }

    @Test
    void nonZeroAvailabilityProbeFailsClosed() {
        assertFalse(AstGrepRunner.isAvailable(argv -> new FinishedProcess("unsupported", 2)));
    }

    @Test
    void probeFailureAndMissingStarterDoNotAppearHealthy() {
        assertFalse(AstGrepRunner.isAvailable(argv -> {
            throw new IllegalStateException("offline fixture");
        }));
        assertThrows(NullPointerException.class, () -> AstGrepRunner.isAvailable(null));
    }

    @Test
    void searchReusesTheBoundedStarterWithoutLaunchingASecondUncontrolledProcess() {
        List<List<String>> commands = new java.util.ArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        List<JsonNode> results = AstGrepRunner.search(
                "Fixture.java", "public class $C {}", null, command -> {
                    commands.add(List.copyOf(command));
                    return calls.getAndIncrement() == 0
                            ? new FinishedProcess("sg 0.1.0", 0)
                            : new FinishedProcess("[{\"text\":\"match\",\"range\":{\"startLine\":1,\"endLine\":1}}]", 0);
                });

        assertEquals(1, results.size());
        assertEquals(List.of("sg", "--version"), commands.get(0));
        assertEquals(List.of("sg", "run", "-p", "public class $C {}", "--json", "Fixture.java"),
                commands.get(1));
        assertFalse(commands.get(1).contains("--update-all"));
    }

    private static final class FinishedProcess extends Process {
        private final InputStream output;
        private final int exitCode;

        private FinishedProcess(String output, int exitCode) {
            this.output = new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
            this.exitCode = exitCode;
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exitCode; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return exitCode; }
        @Override public void destroy() { }
        @Override public Process destroyForcibly() { return this; }
        @Override public boolean isAlive() { return false; }
        @Override public long pid() { return 4444L; }
    }
}
