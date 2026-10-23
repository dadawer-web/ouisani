package com.ouisani.aios.core.controlplane.domain.memory;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** Keeps the P3-07 domain and provider ports independent from transport/storage implementations. */
class MemoryDomainArchitectureTest {

    @Test
    void memoryDomainDoesNotDependOnTransportDatabaseOrConcreteRuntimeProviders() throws Exception {
        Path sourceRoot = Path.of("src/main/java/com/ouisani/aios/core/controlplane/domain/memory");
        try (Stream<Path> files = Files.list(sourceRoot)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                assertFalse(source.contains("com.ouisani.aios.core.network"), file.toString());
                assertFalse(source.contains("com.ouisani.aios.core.persistence"), file.toString());
                assertFalse(source.contains("io.javalin"), file.toString());
                assertFalse(source.contains("QueryEngine"), file.toString());
                assertFalse(source.contains("drivers."), file.toString());
            }
        }
    }
}
