package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ApprovalArchitectureTest {

    @Test
    void approvalBoundaryDoesNotDependOnTransportOrExecution() throws Exception {
        Path root = Path.of("src/main/java/com/ouisani/aios/core/controlplane");
        String source = Files.readString(root.resolve("application/ApprovalService.java"));
        String repository = Files.readString(root.resolve("application/PolicyDecisionRepository.java"));
        assertFalse(source.contains("EventBus"));
        assertFalse(source.contains("Tool.call"));
        assertFalse(source.contains("ProcessBuilder"));
        assertFalse(source.contains("io.javalin"));
        assertFalse(repository.contains("EventBus"));
        assertFalse(repository.contains("QueryEngine"));
    }

    @Test
    void migrationCatalogKeepsPolicyVersionsAfterAgentMessages() {
        var migrations = com.ouisani.aios.core.persistence.sqlite.ControlPlaneMigrations.all();
        assertEquals(14, migrations.stream()
                .filter(value -> value.name().equals("policy_versions"))
                .findFirst().orElseThrow().version());
        assertEquals(15, migrations.stream()
                .filter(value -> value.name().equals("approval_center"))
                .findFirst().orElseThrow().version());
        assertTrue(migrations.getLast().version() >= 15,
                "later additive migrations must not remove the Approval Center migration");
    }
}
