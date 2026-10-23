package com.ouisani.aios.core.controlplane.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ControlPlaneEventArchitectureTest {

    private static final Path EVENT_DOMAIN_ROOT = Path.of(
            "src/main/java/com/ouisani/aios/core/controlplane/event");

    @Test
    void eventDomainDoesNotImportLegacyTransportOrPersistence() throws IOException {
        assertTrue(Files.isDirectory(EVENT_DOMAIN_ROOT));
        List<String> forbidden = List.of(
                "com.ouisani.aios.core.network.EventBus",
                "io.javalin",
                "com.google.gson",
                "com.fasterxml.jackson",
                "org.xerial.sqlitejdbc",
                "com.ouisani.aios.core.tool.QueryEngine",
                "com.ouisani.aios.drivers",
                "com.ouisani.aios.core.memory.providers");
        try (Stream<Path> files = Files.walk(EVENT_DOMAIN_ROOT)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                String source;
                try {
                    source = Files.readString(path, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                forbidden.forEach(token -> assertFalse(source.contains(token),
                        path + " contains forbidden event-domain dependency: " + token));
            });
        }
    }
}
