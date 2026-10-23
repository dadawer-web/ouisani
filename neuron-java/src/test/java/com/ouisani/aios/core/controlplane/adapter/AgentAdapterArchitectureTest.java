package com.ouisani.aios.core.controlplane.adapter;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class AgentAdapterArchitectureTest {

    private static final Path ADAPTER_ROOT = Path.of(
            "src/main/java/com/ouisani/aios/core/controlplane/adapter");

    @Test
    void adapterPortHasNoTransportPersistenceOrConcreteRuntimeDependency() throws IOException {
        assertTrue(Files.isDirectory(ADAPTER_ROOT));
        List<String> forbidden = List.of(
                "com.ouisani.aios.core.network",
                "io.javalin",
                "org.xerial.sqlitejdbc",
                "com.ouisani.aios.core.tool.QueryEngine",
                "com.ouisani.aios.drivers",
                "com.ouisani.aios.core.memory.providers",
                "com.ouisani.aios.core.network.EventBus",
                "java.net.",
                "java.sql.",
                "ExecutorService",
                "new Thread(",
                "Registry");
        try (Stream<Path> files = Files.walk(ADAPTER_ROOT)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                String source;
                try {
                    source = Files.readString(path, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                forbidden.forEach(token -> assertFalse(source.contains(token),
                        path + " contains forbidden dependency or background execution: " + token));
            });
        }
    }

    @Test
    void adapterPackageIsExplicitlyExported() throws IOException {
        String moduleInfo = Files.readString(Path.of("src/main/java/module-info.java"));
        assertTrue(moduleInfo.contains(
                "exports com.ouisani.aios.core.controlplane.adapter;"));
    }
}
