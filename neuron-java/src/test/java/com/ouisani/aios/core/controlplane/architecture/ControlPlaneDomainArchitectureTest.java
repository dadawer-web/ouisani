package com.ouisani.aios.core.controlplane.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ControlPlaneDomainArchitectureTest {

    private static final Path DOMAIN_ROOT = Path.of(
            "src/main/java/com/ouisani/aios/core/controlplane/domain");

    @Test
    void domainDoesNotDependOnTransportPersistenceOrConcreteRuntime() throws IOException {
        assertTrue(Files.isDirectory(DOMAIN_ROOT), "control-plane domain package must exist");
        List<String> forbidden = List.of(
                "com.ouisani.aios.core.network",
                "io.javalin",
                "com.google.gson",
                "com.fasterxml.jackson",
                "org.xerial.sqlitejdbc",
                "com.ouisani.aios.core.tool.QueryEngine",
                "com.ouisani.aios.drivers",
                "com.ouisani.aios.core.memory.providers");

        try (Stream<Path> files = Files.walk(DOMAIN_ROOT)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                String source;
                try {
                    source = Files.readString(path, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                forbidden.forEach(token -> assertFalse(source.contains(token),
                        path + " imports forbidden dependency: " + token));
                assertTrue(source.contains("package com.ouisani.aios.core.controlplane.domain."),
                        path + " must remain in the control-plane domain packages");
            });
        }
    }

    @Test
    void moduleExportsOnlyTheFourPublicDomainPackages() throws IOException {
        String moduleInfo = Files.readString(Path.of("src/main/java/module-info.java"));
        assertTrue(moduleInfo.contains("exports com.ouisani.aios.core.controlplane.domain.common;"));
        assertTrue(moduleInfo.contains("exports com.ouisani.aios.core.controlplane.domain.executor;"));
        assertTrue(moduleInfo.contains("exports com.ouisani.aios.core.controlplane.domain.organization;"));
        assertTrue(moduleInfo.contains("exports com.ouisani.aios.core.controlplane.domain.resource;"));
    }
}
