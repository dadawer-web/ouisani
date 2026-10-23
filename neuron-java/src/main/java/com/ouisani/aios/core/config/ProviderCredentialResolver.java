package com.ouisani.aios.core.config;

import com.ouisani.aios.core.security.SecretVault;
import com.ouisani.aios.operator.secrets.SecretRef;
import com.ouisani.aios.operator.secrets.SecretRefResolver;

import java.util.Map;
import java.util.Optional;

/** Resolves a provider SecretRef at the outbound driver boundary. */
public final class ProviderCredentialResolver {

    private ProviderCredentialResolver() {
    }

    /**
     * Returns a credential only to the caller that is about to construct an
     * outbound provider request.  The configuration and diagnostics retain
     * only the reference, never this value.
     */
    public static Optional<String> resolve(ProviderRuntimeConfig config,
                                           Map<String, String> environment) {
        if (config == null || !config.configured()) return Optional.empty();
        String reference = config.secretRef();
        try {
            if (reference.startsWith("handle:")) {
                String value = SecretVault.instance().resolveHandle(reference);
                return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
            }
            SecretRef ref = SecretRef.parse(reference);
            String value = SecretRefResolver.resolve(ref, environment == null ? Map.of() : environment);
            return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
        } catch (Exception failure) {
            return Optional.empty();
        }
    }

    public static Optional<String> resolve(ProviderRuntimeConfig config) {
        return resolve(config, System.getenv());
    }
}
