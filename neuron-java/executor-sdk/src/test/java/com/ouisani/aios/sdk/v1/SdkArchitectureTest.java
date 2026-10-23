package com.ouisani.aios.sdk.v1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SdkArchitectureTest {
    @Test
    void sdkProductionPackagesDoNotLeakApplicationInfrastructure() throws IOException {
        Path root = Path.of("src/main/java/com/ouisani/aios/sdk/v1");
        assertTrue(Files.isDirectory(root));
        List<String> forbidden = List.of(
                "import com.ouisani.aios.core",
                "io.javalin",
                "org.xerial",
                "QueryEngine",
                "EventBus",
                "Gson",
                "Jackson",
                "SQLite");
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                try {
                    String source = Files.readString(path);
                    assertFalse(forbidden.stream().anyMatch(source::contains),
                            () -> "forbidden dependency in " + path);
                    assertTrue(source.contains("package com.ouisani.aios.sdk.v1"),
                            () -> "unexpected package in " + path);
                } catch (IOException error) {
                    throw new IllegalStateException(error);
                }
            });
        }
    }

    @Test
    void moduleExportsOnlyTheExplicitSdkBoundaries() throws IOException {
        String module = Files.readString(Path.of("src/main/java/module-info.java"));
        assertTrue(module.contains("module com.ouisani.executor.sdk"));
        assertTrue(module.contains("exports com.ouisani.aios.sdk.v1;"));
        assertTrue(module.contains("exports com.ouisani.aios.sdk.v1.spi;"));
        assertTrue(module.contains("exports com.ouisani.aios.sdk.v1.reference;"));
        assertTrue(module.contains("exports com.ouisani.aios.sdk.v1.transport;"));
        assertFalse(module.contains("exports com.ouisani.aios.sdk.v1.internal;"));
    }
}
