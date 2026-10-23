package com.ouisani.aios.user.apps.redteam;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prevents the research agent's report path from regaining a raw mailbox bypass. */
class SecurityAuditorAgentCanonicalBoundaryTest {

    @Test
    void reportSenderUsesCanonicalBoundaryOnly() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/user/apps/redteam/SecurityAuditorAgent.java"),
                StandardCharsets.UTF_8);

        assertTrue(source.contains("SecurityAuditReportMessageSender"));
        assertTrue(source.contains("SecurityAuditReportContext"));
        assertTrue(source.contains("publishReport"));
        assertTrue(source.contains("SECURITY_REPORT_CANONICAL_CONTEXT_REQUIRED"));
        assertFalse(source.contains("new MailMessage"));
        assertFalse(source.contains("TeamRegistry.getInstance()"));
        assertFalse(source.contains("TeamRegistry.getInstance().dispatch"));
    }

    @Test
    void reportBoundaryHasNoDefaultSenderOrContext() {
        SecurityAuditorAgent auditor = new SecurityAuditorAgent("security-auditor");
        auditor.setTarget("127.0.0.1", "8080", "developer");

        assertTrue(auditor.publishReport("must be explicitly scoped", java.time.Instant.EPOCH)
                .reasonCode().equals("SECURITY_REPORT_CANONICAL_CONTEXT_REQUIRED"));
    }
}
