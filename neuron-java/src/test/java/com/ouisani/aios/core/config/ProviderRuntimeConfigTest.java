package com.ouisani.aios.core.config;

import com.ouisani.aios.core.security.SecretVault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderRuntimeConfigTest {

    @TempDir
    Path temp;

    @AfterEach
    void clearTestVault() {
        SecretVault.instance().clearAll();
    }

    @Test
    void explicitReferenceUsesCommandLineOverEnvironmentAndFile() {
        ProviderRuntimeConfig config = ProviderRuntimeConfig.resolve(
                Map.of("provider-endpoint", "http://127.0.0.1:19001",
                        "provider-model", "local-model",
                        "provider-secret-ref", "env:local:PROVIDER_KEY",
                        "provider-enabled", "true"),
                Map.of("AIOS_PROVIDER_ENDPOINT", "https://env.example.invalid",
                        "AIOS_PROVIDER_SECRET_REF", "env:local:OTHER_KEY"),
                Map.of("provider-endpoint", "https://file.example.invalid"),
                RuntimeProfile.EXPERIMENTAL);

        assertTrue(config.configured());
        assertEquals("http://127.0.0.1:19001", config.endpoint());
        assertEquals("local-model", config.model());
        assertEquals("env:local:PROVIDER_KEY", config.secretRef());
        assertEquals(NeuronConfig.ConfigSource.COMMAND_LINE, config.sourceOf("endpoint"));
        assertEquals("<redacted:reference-only>", config.redactedSecretRef());
    }

    @Test
    void rawLegacyKeyOnlyCreatesAnInferredReferenceForExplicitProviderProfiles() {
        ProviderRuntimeConfig experimental = ProviderRuntimeConfig.resolve(
                Map.of(), Map.of("OPENAI_API_KEY", "secret-never-print"), Map.of(),
                RuntimeProfile.EXPERIMENTAL);
        assertTrue(experimental.enabled());
        assertTrue(experimental.configured());
        assertEquals("env:openai:OPENAI_API_KEY", experimental.secretRef());

        ProviderRuntimeConfig local = ProviderRuntimeConfig.resolve(
                Map.of(), Map.of("OPENAI_API_KEY", "secret-never-print"), Map.of(),
                RuntimeProfile.LOCAL);
        assertFalse(local.enabled(), "local must not auto-mount an external provider");
        assertFalse(local.configured());
    }

    @Test
    void credentialResolverSupportsEnvironmentAndSecretVaultHandleWithoutLeakingValue() {
        ProviderRuntimeConfig environment = new ProviderRuntimeConfig(
                "openai", "http://127.0.0.1:19002", "test-model",
                "env:local:PROVIDER_KEY", true, Map.of());
        assertEquals("secret-from-env", ProviderCredentialResolver.resolve(environment,
                Map.of("PROVIDER_KEY", "secret-from-env")).orElseThrow());

        SecretVault.instance().registerSecret("provider", "test", "secret-from-vault");
        ProviderRuntimeConfig handle = new ProviderRuntimeConfig(
                "openai", "http://127.0.0.1:19002", "test-model", "handle:provider:test",
                true, Map.of());
        assertEquals("secret-from-vault", ProviderCredentialResolver.resolve(handle,
                Map.of()).orElseThrow());

        Path work = temp.resolve("work");
        NeuronConfig config = NeuronConfig.fromSources(Map.of(), Map.of(
                "AIOS_PROFILE", "experimental",
                "AIOS_PROVIDER_ENABLED", "true",
                "AIOS_PROVIDER_ENDPOINT", "http://127.0.0.1:19002",
                "AIOS_PROVIDER_MODEL", "test-model",
                "AIOS_PROVIDER_SECRET_REF", "env:local:PROVIDER_KEY",
                "PROVIDER_KEY", "secret-never-print"), Map.of(), temp, work, 21);
        String diagnostics = StartupValidator.diagnostics(config);
        assertTrue(StartupValidator.inspect(config).valid(), diagnostics);
        assertFalse(diagnostics.contains("secret-never-print"));
        assertTrue(diagnostics.contains("providerSecretRef=<redacted:reference-only>"));
    }

    @Test
    void enabledProviderWithDanglingSecretRefFailsBeforeOutboundStartup() {
        Path work = temp.resolve("work-missing-secret");
        NeuronConfig config = NeuronConfig.fromSources(Map.of(), Map.of(
                "AIOS_PROFILE", "team",
                "AIOS_FORMAL_IDENTITY", "operator@example.test",
                "AIOS_GATEWAY_SECRET", "gateway-secret",
                "AIOS_PROVIDER_ENABLED", "true",
                "AIOS_PROVIDER_ENDPOINT", "https://provider.example.invalid",
                "AIOS_PROVIDER_MODEL", "model-v1",
                "AIOS_PROVIDER_SECRET_REF", "env:provider:MISSING_PROVIDER_KEY"), Map.of(),
                temp, work, 21);

        StartupValidator.ValidationResult result = StartupValidator.inspectResolved(
                config, Map.of());

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue ->
                issue.contains("SecretRef cannot be resolved")), result.issues().toString());
    }

    @Test
    void resolvedSecretRefPassesWithoutExposingCredential() {
        Path work = temp.resolve("work-resolved-secret");
        NeuronConfig config = NeuronConfig.fromSources(Map.of(), Map.of(
                "AIOS_PROFILE", "team",
                "AIOS_FORMAL_IDENTITY", "operator@example.test",
                "AIOS_GATEWAY_SECRET", "gateway-secret",
                "AIOS_PROVIDER_ENABLED", "true",
                "AIOS_PROVIDER_ENDPOINT", "https://provider.example.invalid",
                "AIOS_PROVIDER_MODEL", "model-v1",
                "AIOS_PROVIDER_SECRET_REF", "env:provider:PROVIDER_KEY"), Map.of(),
                temp, work, 21);

        ProviderRuntimeConfig provider = config.provider();
        StartupValidator.ValidationResult result = StartupValidator.inspectResolved(
                config, provider, Map.of("PROVIDER_KEY", "secret-never-print"));

        assertTrue(result.valid(), result.issues().toString());
        assertFalse(StartupValidator.diagnostics(config).contains("secret-never-print"));
    }
}
