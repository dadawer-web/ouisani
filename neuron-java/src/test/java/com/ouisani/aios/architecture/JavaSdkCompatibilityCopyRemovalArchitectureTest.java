package com.ouisani.aios.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P4-03 compatibility-copy fence.
 *
 * <p>The public SDK is owned by the independent Maven artifact.  Keeping a
 * second source copy in the application would make API changes and security
 * fixes diverge, so this test fails if Java SDK sources reappear under the
 * application source or test roots.</p>
 */
class JavaSdkCompatibilityCopyRemovalArchitectureTest {

    @Test
    void applicationDoesNotContainSdkSourceCopy() throws IOException {
        assertNoJavaSources(Path.of("src/main/java/com/ouisani/aios/sdk/v1"));
        assertNoJavaSources(Path.of("src/test/java/com/ouisani/aios/sdk/v1"));
    }

    @Test
    void applicationRequiresArtifactAndDoesNotExportSdkPackages() throws IOException {
        String moduleInfo = Files.readString(Path.of("src/main/java/module-info.java"));

        assertTrue(moduleInfo.contains("requires com.ouisani.executor.sdk;"));
        assertFalse(moduleInfo.contains("exports com.ouisani.aios.sdk.v1;"));
        assertFalse(moduleInfo.contains("exports com.ouisani.aios.sdk.v1.spi;"));
        assertFalse(moduleInfo.contains("exports com.ouisani.aios.sdk.v1.reference;"));
        assertFalse(moduleInfo.contains("exports com.ouisani.aios.sdk.v1.transport;"));
    }

    private static void assertNoJavaSources(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> files = Files.walk(root)) {
            assertTrue(files.noneMatch(path -> Files.isRegularFile(path)
                            && path.getFileName().toString().endsWith(".java")),
                    () -> "SDK compatibility source copy exists under " + root);
        }
    }
}
