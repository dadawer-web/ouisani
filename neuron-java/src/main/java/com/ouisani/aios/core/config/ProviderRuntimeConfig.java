package com.ouisani.aios.core.config;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable, non-secret configuration for an outbound model provider.
 *
 * <p>The provider endpoint and model are configuration facts.  Credentials
 * are represented only by a {@code SecretRef}; this object deliberately does
 * not contain an API key.  Resolution happens once at the controlled driver
 * boundary, immediately before a provider request is built.</p>
 */
public record ProviderRuntimeConfig(
        String providerId,
        String endpoint,
        String model,
        String secretRef,
        boolean enabled,
        Map<String, NeuronConfig.ConfigSource> sources
) {

    public ProviderRuntimeConfig {
        providerId = required(providerId, "providerId");
        endpoint = optional(endpoint);
        model = optional(model);
        secretRef = optional(secretRef);
        sources = Map.copyOf(sources == null ? Map.of() : sources);
    }

    public boolean configured() {
        return enabled && endpoint != null && model != null && secretRef != null;
    }

    public boolean hasReference() {
        return secretRef != null;
    }

    /** Only a stable diagnostic marker; never returns a SecretRef body. */
    public String redactedSecretRef() {
        return secretRef == null ? "<redacted:absent>" : "<redacted:reference-only>";
    }

    public NeuronConfig.ConfigSource sourceOf(String key) {
        return sources.getOrDefault(key, NeuronConfig.ConfigSource.SAFE_DEFAULT);
    }

    /**
     * Resolve the provider settings using command line, environment, file,
     * then safe defaults.  Raw environment values are inspected only for
     * presence when they are legacy credential variables; their contents are
     * never copied into this record.
     */
    public static ProviderRuntimeConfig resolve(Map<String, String> commandLine,
                                                Map<String, String> environment,
                                                Map<String, String> configFile,
                                                RuntimeProfile profile) {
        Map<String, String> cli = commandLine == null ? Map.of() : commandLine;
        Map<String, String> env = environment == null ? Map.of() : environment;
        Map<String, String> file = configFile == null ? Map.of() : configFile;

        Resolved provider = first(cli, env, file, "provider-id", "openai-provider");
        Resolved endpoint = first(cli, env, file, "provider-endpoint", "openai-base-url",
                "base-url");
        Resolved model = first(cli, env, file, "provider-model", "openai-model", "model");
        Resolved reference = first(cli, env, file, "provider-secret-ref", "openai-secret-ref",
                "openai-api-key-ref", "api-key-ref");
        Resolved enabledValue = first(cli, env, file, "provider-enabled", "llm-enabled");

        boolean legacyCredentialPresent = containsAny(env, "openai-api-key", "provider-api-key");
        if (reference == null && legacyCredentialPresent) {
            reference = new Resolved("env:openai:OPENAI_API_KEY", NeuronConfig.ConfigSource.ENVIRONMENT);
        }

        boolean explicitlyEnabled = enabledValue != null;
        boolean enabled = explicitlyEnabled
                ? parseBoolean(enabledValue.value(), "provider-enabled")
                : reference != null && (profile == RuntimeProfile.EXPERIMENTAL
                        || profile == RuntimeProfile.TEAM);

        String providerId = provider == null ? "openai" : provider.value();
        String providerEndpoint = endpoint == null ? "https://api.openai.com" : endpoint.value();
        String providerModel = model == null ? "gpt-4o-mini" : model.value();
        Map<String, NeuronConfig.ConfigSource> sources = new LinkedHashMap<>();
        sources.put("providerId", source(provider));
        sources.put("endpoint", source(endpoint));
        sources.put("model", source(model));
        sources.put("secretRef", reference == null
                ? NeuronConfig.ConfigSource.SAFE_DEFAULT : reference.source());
        sources.put("enabled", explicitlyEnabled ? enabledValue.source()
                : reference == null ? NeuronConfig.ConfigSource.SAFE_DEFAULT
                : NeuronConfig.ConfigSource.DERIVED);
        return new ProviderRuntimeConfig(providerId, providerEndpoint, providerModel,
                reference == null ? null : reference.value(), enabled, sources);
    }

    private static NeuronConfig.ConfigSource source(Resolved value) {
        return value == null ? NeuronConfig.ConfigSource.SAFE_DEFAULT : value.source();
    }

    private static Resolved first(Map<String, String> commandLine,
                                  Map<String, String> environment,
                                  Map<String, String> configFile,
                                  String... keys) {
        Resolved result = find(commandLine, keys, NeuronConfig.ConfigSource.COMMAND_LINE);
        if (result != null) return result;
        result = find(environment, keys, NeuronConfig.ConfigSource.ENVIRONMENT);
        if (result != null) return result;
        return find(configFile, keys, NeuronConfig.ConfigSource.CONFIG_FILE);
    }

    private static Resolved find(Map<String, String> values, String[] keys,
                                 NeuronConfig.ConfigSource source) {
        for (String key : keys) {
            String expected = normalize(key);
            for (Map.Entry<String, String> entry : values.entrySet()) {
                if (entry.getValue() == null) continue;
                String actual = normalize(entry.getKey());
                if (actual.equals(expected) || actual.equals("aios-" + expected)) {
                    if (!entry.getValue().isBlank()) {
                        return new Resolved(entry.getValue().trim(), source);
                    }
                }
            }
        }
        return null;
    }

    private static boolean containsAny(Map<String, String> values, String... keys) {
        for (String key : keys) {
            String expected = normalize(key);
            for (Map.Entry<String, String> entry : values.entrySet()) {
                if (entry.getValue() == null || entry.getValue().isBlank()) continue;
                String actual = normalize(entry.getKey());
                if (actual.equals(expected) || actual.equals("aios-" + expected)) return true;
            }
        }
        return false;
    }

    private static boolean parseBoolean(String raw, String key) {
        if ("true".equalsIgnoreCase(raw) || "1".equals(raw)) return true;
        if ("false".equalsIgnoreCase(raw) || "0".equals(raw)) return false;
        throw new IllegalArgumentException("Invalid boolean configuration value for " + key);
    }

    private static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase().replace('_', '-').replace('.', '-');
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record Resolved(String value, NeuronConfig.ConfigSource source) {
        private Resolved {
            Objects.requireNonNull(value, "resolved provider value");
            Objects.requireNonNull(source, "resolved provider source");
        }
    }
}
