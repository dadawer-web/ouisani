package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the P2-02 domain pure and the migration append-only. */
class DelegationLeaseArchitectureTest {

    @Test
    void delegationDomainDoesNotDependOnPersistenceTransportOrExecution() throws Exception {
        for (String file : List.of("DelegationBudget.java", "DelegationChainSummary.java",
                "DelegationLease.java", "DelegationLeaseStatus.java",
                "DelegationResourceScope.java")) {
            String source = Files.readString(Path.of(
                    "src/main/java/com/ouisani/aios/core/controlplane/domain/delegation/" + file));
            assertFalse(source.contains("java.sql"), file);
            assertFalse(source.contains("com.google.gson"), file);
            assertFalse(source.contains("io.javalin"), file);
            assertFalse(source.contains("EventBus"), file);
            assertFalse(source.contains("QueryEngine"), file);
            assertFalse(source.contains("ToolRegistry"), file);
        }
    }

    @Test
    void migrationIsAnIndependentAppendOnlyVersion() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/persistence/sqlite/DelegationLeaseMigrations.java"));
        assertTrue(source.contains("new SqliteMigration(12, \"delegation_leases\""));
        assertTrue(source.contains("parent_delegation_id"));
        assertTrue(source.contains("status IN ('ACTIVE', 'REVOKED', 'EXPIRED')"));
    }
}
