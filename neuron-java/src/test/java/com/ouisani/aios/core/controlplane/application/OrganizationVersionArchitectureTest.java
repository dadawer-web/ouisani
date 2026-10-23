package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrganizationVersionArchitectureTest {

    @Test
    void immutableDomainVersionDoesNotDependOnTransportOrPersistence() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/domain/organization/OrganizationVersion.java"));
        assertFalse(source.contains("java.sql"));
        assertFalse(source.contains("com.google.gson"));
        assertFalse(source.contains("io.javalin"));
        assertFalse(source.contains("MissionApplicationService"));
        assertFalse(source.contains("EventBus"));
        assertTrue(source.contains("OrganizationVersionStatus"));
        assertTrue(source.contains("List.copyOf"));
    }
}
