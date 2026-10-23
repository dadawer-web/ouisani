package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.security.SecretVault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalAdapterCompositionSecretResolutionTest {

    @AfterEach
    void clearTestVault() {
        SecretVault.instance().clearAll();
    }

    @Test
    void handleReferenceUsesTheProcessSecretVault() {
        SecretVault.instance().registerSecret("adapter", "http", "test-secret");

        String resolved = LocalAdapterComposition.resolveSecretRef(
                new HttpAgentAdapter.SecretRef("handle:adapter:http"),
                ignored -> "compatibility-value");

        assertEquals("test-secret", resolved);
    }

    @Test
    void legacyPlainReferenceStillUsesInjectedResolver() {
        String resolved = LocalAdapterComposition.resolveSecretRef(
                new HttpAgentAdapter.SecretRef("AIOS_LOCAL_HTTP_ADAPTER_SECRET"),
                ignored -> "compatibility-value");

        assertEquals("compatibility-value", resolved);
    }

    @Test
    void unsupportedExecReferenceFailsClosed() {
        String resolved = LocalAdapterComposition.resolveSecretRef(
                new HttpAgentAdapter.SecretRef("exec:adapter:command"),
                ignored -> "must-not-be-used");

        assertEquals("", resolved);
    }
}
