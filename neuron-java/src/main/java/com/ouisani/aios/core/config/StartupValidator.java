package com.ouisani.aios.core.config;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 启动前的统一配置校验和脱敏诊断。
 */
public final class StartupValidator {

    private static final long LOCAL_SESSION_TTL_MAX_SECONDS = 15 * 60L;

    private StartupValidator() {
    }

    public record ValidationResult(List<String> issues) {
        public ValidationResult {
            issues = List.copyOf(issues == null ? List.of() : issues);
        }

        public boolean valid() {
            return issues.isEmpty();
        }
    }

    /**
     * 返回所有问题，不执行创建目录、连接数据库或启动网络服务等副作用。
     */
    public static ValidationResult inspect(NeuronConfig config) {
        if (config == null) {
            return new ValidationResult(List.of("NeuronConfig is null"));
        }

        List<String> issues = new ArrayList<>();
        if (config.javaMajorVersion() != 21) {
            issues.add("Java feature version must be 21, actual " + config.javaMajorVersion());
        }
        if (config.port() < 0 || config.port() > 65535) {
            issues.add("Port must be between 0 and 65535, actual " + config.port());
        }
        if (config.bindAddress().isBlank()) {
            issues.add("Bind address cannot be blank");
        }

        boolean loopback = isLoopback(config.bindAddress());
        if ((config.profile() == RuntimeProfile.LOCAL || config.profile() == RuntimeProfile.TEST)
                && !loopback) {
            issues.add(config.profile().value() + " profile only permits loopback bind address, actual "
                    + config.bindAddress());
        }
        if (config.profile() == RuntimeProfile.LOCAL
                && (config.sessionTtlSeconds() <= 0
                || config.sessionTtlSeconds() > LOCAL_SESSION_TTL_MAX_SECONDS)) {
            issues.add("local profile requires a positive short-lived session TTL <= "
                    + LOCAL_SESSION_TTL_MAX_SECONDS + " seconds");
        }
        if (config.sessionTtlSeconds() <= 0) {
            issues.add("Session TTL must be positive");
        }
        if (config.heartbeatSuspectAfterSeconds() <= 0) {
            issues.add("heartbeat suspect window must be positive");
        }
        if (config.heartbeatOfflineAfterSeconds() <= 0) {
            issues.add("heartbeat offline window must be positive");
        } else if (config.heartbeatOfflineAfterSeconds()
                <= config.heartbeatSuspectAfterSeconds()) {
            issues.add("heartbeat offline window must be greater than suspect window");
        }

        if (config.profile() == RuntimeProfile.TEAM) {
            if (isBlank(config.formalIdentity())) {
                issues.add("team profile requires a formal identity");
            }
            if (!config.hasGatewaySecret()) {
                issues.add("team profile requires a configured gateway Secret");
            }
            if (config.authMode() != NeuronConfig.AuthMode.TOKEN) {
                issues.add("team profile requires token authentication");
            }
        }

        if (!loopback && (config.authMode() == NeuronConfig.AuthMode.NONE
                || config.authMode() == NeuronConfig.AuthMode.LOOPBACK_EPHEMERAL
                || !config.hasGatewaySecret())) {
            issues.add("non-loopback bind requires configured token authentication");
        }
        if (config.authMode() == NeuronConfig.AuthMode.TOKEN && !config.hasGatewaySecret()) {
            issues.add("token authentication requires a configured gateway Secret");
        }

        if (config.profile() != RuntimeProfile.EXPERIMENTAL
                && !config.experimentalModules().isEmpty()) {
            issues.add("experimental modules require the experimental profile");
        }

        if (config.localHttpAdapterEndpoint() != null) {
            try {
                java.net.URI endpoint = java.net.URI.create(config.localHttpAdapterEndpoint());
                boolean http = "http".equalsIgnoreCase(endpoint.getScheme())
                        || "https".equalsIgnoreCase(endpoint.getScheme());
                boolean loopbackEndpoint = endpoint.getHost() != null
                        && isLoopback(endpoint.getHost());
                if (!http || endpoint.getQuery() != null || endpoint.getFragment() != null) {
                    issues.add("local HTTP adapter endpoint must be http(s) without query or fragment");
                }
                if ((config.profile() == RuntimeProfile.LOCAL || config.profile() == RuntimeProfile.TEST)
                        && !loopbackEndpoint) {
                    issues.add("local HTTP adapter endpoint must use loopback in local/test profile");
                }
            } catch (IllegalArgumentException invalid) {
                issues.add("local HTTP adapter endpoint is invalid");
            }
        }

        ProviderRuntimeConfig provider = config.provider();
        if (provider.enabled() && !provider.providerId().equals("openai")) {
            issues.add("providerId has no installed driver: " + provider.providerId());
        }
        if (provider.enabled() && config.profile() != RuntimeProfile.EXPERIMENTAL
                && config.profile() != RuntimeProfile.TEAM) {
            issues.add("external provider requires experimental or team profile");
        }
        if (provider.enabled() && (provider.endpoint() == null || provider.endpoint().isBlank())) {
            issues.add("enabled provider requires an endpoint");
        } else if (provider.endpoint() != null) {
            try {
                java.net.URI endpoint = java.net.URI.create(provider.endpoint());
                boolean http = "http".equalsIgnoreCase(endpoint.getScheme())
                        || "https".equalsIgnoreCase(endpoint.getScheme());
                if (!http || endpoint.getHost() == null || endpoint.getQuery() != null
                        || endpoint.getFragment() != null) {
                    issues.add("provider endpoint must be an absolute http(s) URL without query or fragment");
                }
            } catch (IllegalArgumentException invalid) {
                issues.add("provider endpoint is invalid");
            }
        }
        if (provider.enabled() && (provider.model() == null || provider.model().isBlank())) {
            issues.add("enabled provider requires a model");
        }
        if (provider.enabled() && !provider.hasReference()) {
            issues.add("enabled provider requires a SecretRef");
        }

        checkDataRoot(config, issues);
        checkDatabasePath(config, issues);
        return new ValidationResult(issues);
    }

    /**
     * 启动入口使用的 fail-fast 校验。
     */
    public static void validate(NeuronConfig config) {
        ValidationResult result = inspect(config);
        if (!result.valid()) {
            throw new IllegalStateException("NeuronConfig validation failed: "
                    + String.join("; ", result.issues()));
        }
    }

    /**
     * Validate the resolved credential at the application boundary.  The
     * ordinary structural inspection intentionally does not read secret
     * values, but an enabled outbound provider must not be allowed to start
     * with a dangling SecretRef.
     */
    public static ValidationResult inspectResolved(NeuronConfig config) {
        return inspectResolved(config, config == null ? null : config.provider(), System.getenv());
    }

    /** Inspect a configuration against an explicit environment snapshot. */
    public static ValidationResult inspectResolved(NeuronConfig config,
                                                   Map<String, String> environment) {
        return inspectResolved(config, config == null ? null : config.provider(), environment);
    }

    /**
     * Variant used by the CLI compatibility path, where an explicitly
     * enabled experimental dotenv source can produce a resolved provider
     * object without changing the immutable base configuration.
     */
    public static ValidationResult inspectResolved(NeuronConfig config,
                                                   ProviderRuntimeConfig provider,
                                                   Map<String, String> environment) {
        List<String> issues = new ArrayList<>(inspect(config).issues());
        if (provider != null && provider.enabled() && provider.configured()
                && ProviderCredentialResolver.resolve(provider, environment).isEmpty()) {
            issues.add("enabled provider SecretRef cannot be resolved; refusing outbound startup");
        }
        return new ValidationResult(issues);
    }

    /** Fail-fast form of {@link #inspectResolved(NeuronConfig)}. */
    public static void validateResolved(NeuronConfig config) {
        validateResolved(config, config == null ? null : config.provider(), System.getenv());
    }

    /** Fail-fast form for a provider resolved from an explicit compatibility source. */
    public static void validateResolved(NeuronConfig config,
                                        ProviderRuntimeConfig provider,
                                        Map<String, String> environment) {
        ValidationResult result = inspectResolved(config, provider, environment);
        if (!result.valid()) {
            throw new IllegalStateException("NeuronConfig validation failed: "
                    + String.join("; ", result.issues()));
        }
    }

    /**
     * 只展示有效配置的非敏感字段和来源；不会输出 Secret 或身份正文。
     */
    public static String diagnostics(NeuronConfig config) {
        if (config == null) {
            return "[NeuronConfig] <null>";
        }
        ValidationResult result = inspect(config);
        StringBuilder out = new StringBuilder();
        out.append("[NeuronConfig] startup diagnostics\n");
        append(out, "profile", config.profile().value(), config.sourceOf("profile"));
        append(out, "javaMajorVersion", Integer.toString(config.javaMajorVersion()),
                config.sourceOf("javaMajorVersion"));
        append(out, "port", Integer.toString(config.port()), config.sourceOf("port"));
        append(out, "bindAddress", config.bindAddress(), config.sourceOf("bindAddress"));
        append(out, "dataRoot", config.dataRoot().toString(), config.sourceOf("dataRoot"));
        append(out, "databasePath", config.databasePath().toString(), config.sourceOf("databasePath"));
        append(out, "databaseVersion", NeuronConfig.DATABASE_VERSION, NeuronConfig.ConfigSource.SAFE_DEFAULT);
        append(out, "authMode", config.authMode().value(), config.sourceOf("authMode"));
        append(out, "gatewaySecret", config.hasGatewaySecret() ? "<redacted:configured>" : "<redacted:absent>",
                config.sourceOf("gatewaySecret"));
        append(out, "formalIdentity", isBlank(config.formalIdentity())
                ? "<redacted:absent>" : "<redacted:configured>", config.sourceOf("formalIdentity"));
        append(out, "sessionTtlSeconds", Long.toString(config.sessionTtlSeconds()),
                config.sourceOf("sessionTtlSeconds"));
        append(out, "heartbeatSuspectAfterSeconds",
                Long.toString(config.heartbeatSuspectAfterSeconds()),
                config.sourceOf("heartbeatSuspectAfterSeconds"));
        append(out, "heartbeatOfflineAfterSeconds",
                Long.toString(config.heartbeatOfflineAfterSeconds()),
                config.sourceOf("heartbeatOfflineAfterSeconds"));
        append(out, "experimentalModules", config.experimentalModules().toString(),
                config.sourceOf("experimentalModules"));
        append(out, "localBuiltinExecutorId", config.localBuiltinExecutorId(),
                config.sourceOf("localBuiltinExecutorId"));
        append(out, "localHttpExecutorId", config.localHttpExecutorId(),
                config.sourceOf("localHttpExecutorId"));
        append(out, "localHttpAdapterEndpoint", config.localHttpAdapterEndpoint() == null
                ? "<not-mounted>" : config.localHttpAdapterEndpoint(),
                config.sourceOf("localHttpAdapterEndpoint"));
        append(out, "localHttpAdapterSecretRef", "<redacted:reference-only>",
                config.sourceOf("localHttpAdapterSecretRef"));
        append(out, "localHttpAdapterNodeId", config.localHttpAdapterNodeId(),
                config.sourceOf("localHttpAdapterNodeId"));
        append(out, "providerEnabled", Boolean.toString(config.provider().enabled()),
                config.sourceOf("providerEnabled"));
        append(out, "providerId", config.provider().providerId(),
                config.sourceOf("providerId"));
        append(out, "providerEndpoint", config.provider().endpoint() == null
                ? "<disabled>" : config.provider().endpoint(),
                config.sourceOf("providerEndpoint"));
        append(out, "providerModel", config.provider().model() == null
                ? "<disabled>" : config.provider().model(),
                config.sourceOf("providerModel"));
        append(out, "providerSecretRef", config.provider().redactedSecretRef(),
                config.sourceOf("providerSecretRef"));
        append(out, "configFile", config.configFile() == null ? "<none>" : config.configFile().toString(),
                config.configFile() == null
                        ? NeuronConfig.ConfigSource.SAFE_DEFAULT
                        : NeuronConfig.ConfigSource.CONFIG_FILE);
        if (config.legacySourceRootDataDetected()) {
            out.append("compatibilityWarning=legacy source-root data detected; no data moved or deleted\n");
        }
        out.append("validation=").append(result.valid() ? "PASS" : "FAIL").append('\n');
        for (String issue : result.issues()) {
            out.append("validationIssue=").append(issue).append('\n');
        }
        return out.toString();
    }

    private static void append(StringBuilder out, String key, String value, NeuronConfig.ConfigSource source) {
        out.append(key).append('=').append(value).append(" [source=")
                .append(source).append("]\n");
    }

    private static void checkDataRoot(NeuronConfig config, List<String> issues) {
        Path dataRoot = config.dataRoot();
        if (!dataRoot.isAbsolute()) {
            issues.add("dataRoot must be absolute");
            return;
        }
        if (dataRoot.equals(config.workingDirectory())
                || Files.isRegularFile(dataRoot.resolve("pom.xml"))) {
            issues.add("dataRoot must not point at the source directory: " + dataRoot);
        }
        checkWritableDirectory(dataRoot, "dataRoot", issues);
    }

    private static void checkDatabasePath(NeuronConfig config, List<String> issues) {
        Path databasePath = config.databasePath();
        if (!databasePath.isAbsolute()) {
            issues.add("databasePath must be absolute");
            return;
        }
        if (Files.exists(databasePath) && Files.isDirectory(databasePath)) {
            issues.add("databasePath must be a file path, not a directory: " + databasePath);
        }
        Path parent = databasePath.getParent();
        if (parent == null) {
            issues.add("databasePath must have a parent directory");
        } else {
            checkWritableDirectory(parent, "database parent", issues);
        }
    }

    private static void checkWritableDirectory(Path path, String label, List<String> issues) {
        if (Files.exists(path)) {
            if (!Files.isDirectory(path)) {
                issues.add(label + " is not a directory: " + path);
            } else if (!Files.isWritable(path)) {
                issues.add(label + " is not writable: " + path);
            }
            return;
        }

        Path ancestor = path.getParent();
        while (ancestor != null && !Files.exists(ancestor)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor == null || !Files.isDirectory(ancestor) || !Files.isWritable(ancestor)) {
            issues.add(label + " has no writable existing ancestor: " + path);
        }
    }

    private static boolean isLoopback(String address) {
        if ("localhost".equalsIgnoreCase(address)
                || "::1".equals(address)
                || "[::1]".equals(address)
                || address.startsWith("127.")) {
            return true;
        }
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
