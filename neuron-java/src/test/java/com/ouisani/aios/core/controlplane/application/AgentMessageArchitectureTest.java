package com.ouisani.aios.core.controlplane.application;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the structured message boundary transport-free and append-only. */
class AgentMessageArchitectureTest {

    @Test
    void messageDomainHasNoPersistenceTransportOrProviderDependency() throws Exception {
        Path root = Path.of("src/main/java/com/ouisani/aios/core/controlplane/domain/message");
        try (var files = Files.list(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                assertFalse(source.contains("java.sql"), file.toString());
                assertFalse(source.contains("com.google.gson"), file.toString());
                assertFalse(source.contains("com.ouisani.aios.core.network.EventBus"), file.toString());
                assertFalse(source.contains("QueryEngine"), file.toString());
                assertFalse(source.contains("io.javalin"), file.toString());
                assertFalse(source.contains("Throwable"), file.toString());
            }
        }
        String service = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/application/AgentMessageService.java"));
        assertFalse(service.contains("com.ouisani.aios.core.network.EventBus"));
        assertFalse(service.contains("com.ouisani.aios.core.team."));
        assertTrue(Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyAgentMessageEventAdapter.java"))
                .contains("com.ouisani.aios.core.network.EventBus"));
        String mailboxProjection = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/integration/LegacyAgentMailboxProjection.java"));
        assertTrue(mailboxProjection.contains("AgentMessageCodec.encode(message)"));
        assertTrue(mailboxProjection.contains("One-way compatibility projection"));
    }

    @Test
    void migrationIsIndependentVersionThirteen() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/persistence/sqlite/AgentMessageMigrations.java"));
        assertTrue(source.contains("new SqliteMigration(13, \"agent_messages\""));
        assertTrue(source.contains("agent_message_deliveries"));
        assertTrue(source.contains("agent_message_audit"));
        assertTrue(source.contains("UNIQUE (run_id, from_agent_instance_id, sequence)"));
    }
}
