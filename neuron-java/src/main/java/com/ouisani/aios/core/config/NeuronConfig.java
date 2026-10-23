package com.ouisani.aios.core.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import com.ouisani.aios.core.controlplane.domain.health.HeartbeatWindow;

/**
 * 一次加载的不可变 Neuron 运行配置。
 *
 * <p>解析优先级固定为：命令行 &gt; 环境变量 &gt; 配置文件 &gt; 安全默认值。
 * 该类只保存已经解析的值；业务代码不应在运行中重新读取环境变量。</p>
 */
public final class NeuronConfig {

    /** 与当前 pom 中的 SQLite JDBC 依赖对应的诊断版本标识。 */
    public static final String DATABASE_VERSION = "sqlite-jdbc-3.53.2.1";

    public enum ConfigSource {
        COMMAND_LINE,
        ENVIRONMENT,
        CONFIG_FILE,
        SAFE_DEFAULT,
        DERIVED
    }

    public enum AuthMode {
        NONE("none"),
        TOKEN("token"),
        LOOPBACK_EPHEMERAL("loopback-ephemeral");

        private final String value;

        AuthMode(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }

        public static AuthMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return LOOPBACK_EPHEMERAL;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
            return switch (normalized) {
                case "none", "disabled", "off", "anonymous" -> NONE;
                case "token", "bearer", "shared-secret" -> TOKEN;
                case "loopback-ephemeral", "ephemeral", "local" -> LOOPBACK_EPHEMERAL;
                default -> throw new IllegalArgumentException(
                        "Unknown auth mode: " + raw + ". Expected none, token, or loopback-ephemeral");
            };
        }
    }

    private record Resolved<T>(T value, ConfigSource source) {
    }

    private final RuntimeProfile profile;
    private final int javaMajorVersion;
    private final int port;
    private final Path dataRoot;
    private final Path databasePath;
    private final String bindAddress;
    private final AuthMode authMode;
    private final String gatewaySecret;
    private final String formalIdentity;
    private final long sessionTtlSeconds;
    private final long heartbeatSuspectAfterSeconds;
    private final long heartbeatOfflineAfterSeconds;
    private final Set<String> experimentalModules;
    private final String localBuiltinExecutorId;
    private final String localHttpExecutorId;
    private final String localHttpAdapterEndpoint;
    private final String localHttpAdapterSecretRef;
    private final String localHttpAdapterNodeId;
    private final ProviderRuntimeConfig provider;
    private final Path configFile;
    private final Path workingDirectory;
    private final Map<String, ConfigSource> sources;
    private final boolean legacySourceRootDataDetected;

    private NeuronConfig(
            RuntimeProfile profile,
            int javaMajorVersion,
            int port,
            Path dataRoot,
            Path databasePath,
            String bindAddress,
            AuthMode authMode,
            String gatewaySecret,
            String formalIdentity,
            long sessionTtlSeconds,
            long heartbeatSuspectAfterSeconds,
            long heartbeatOfflineAfterSeconds,
            Set<String> experimentalModules,
            String localBuiltinExecutorId,
            String localHttpExecutorId,
            String localHttpAdapterEndpoint,
            String localHttpAdapterSecretRef,
            String localHttpAdapterNodeId,
            ProviderRuntimeConfig provider,
            Path configFile,
            Path workingDirectory,
            Map<String, ConfigSource> sources,
            boolean legacySourceRootDataDetected
    ) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.javaMajorVersion = javaMajorVersion;
        this.port = port;
        this.dataRoot = Objects.requireNonNull(dataRoot, "dataRoot").toAbsolutePath().normalize();
        this.databasePath = Objects.requireNonNull(databasePath, "databasePath").toAbsolutePath().normalize();
        this.bindAddress = requireText(bindAddress, "bindAddress");
        this.authMode = Objects.requireNonNull(authMode, "authMode");
        this.gatewaySecret = blankToNull(gatewaySecret);
        this.formalIdentity = blankToNull(formalIdentity);
        this.sessionTtlSeconds = sessionTtlSeconds;
        this.heartbeatSuspectAfterSeconds = heartbeatSuspectAfterSeconds;
        this.heartbeatOfflineAfterSeconds = heartbeatOfflineAfterSeconds;
        this.experimentalModules = Set.copyOf(experimentalModules == null ? Set.of() : experimentalModules);
        this.localBuiltinExecutorId = requireText(localBuiltinExecutorId, "localBuiltinExecutorId");
        this.localHttpExecutorId = requireText(localHttpExecutorId, "localHttpExecutorId");
        this.localHttpAdapterEndpoint = blankToNull(localHttpAdapterEndpoint);
        this.localHttpAdapterSecretRef = requireText(localHttpAdapterSecretRef,
                "localHttpAdapterSecretRef");
        this.localHttpAdapterNodeId = requireText(localHttpAdapterNodeId, "localHttpAdapterNodeId");
        this.provider = Objects.requireNonNull(provider, "provider configuration");
        this.configFile = configFile == null ? null : configFile.toAbsolutePath().normalize();
        this.workingDirectory = Objects.requireNonNull(workingDirectory, "workingDirectory")
                .toAbsolutePath().normalize();
        this.sources = Map.copyOf(sources == null ? Map.of() : sources);
        this.legacySourceRootDataDetected = legacySourceRootDataDetected;
    }

    /**
     * 从当前进程参数、环境变量和默认配置文件加载一次配置。
     */
    public static NeuronConfig load(String[] args) {
        Path workingDirectory = absolutePath(System.getProperty("user.dir", "."));
        Path userHome = absolutePath(System.getProperty("user.home", "."));
        Map<String, String> commandLine = parseCommandLine(args);
        Map<String, String> environment = normalizeMap(System.getenv());
        Path configFile = selectConfigFile(commandLine, environment, workingDirectory, userHome);
        Map<String, String> fileValues = readConfigFile(configFile);
        return resolve(commandLine, environment, fileValues, userHome, workingDirectory,
                Runtime.version().feature(), configFile);
    }

    /**
     * 为离线测试和嵌入式启动器提供确定性的来源解析入口。
     *
     * <p>调用方可以显式提供四类来源；仍然使用与生产加载器相同的优先级。</p>
     */
    public static NeuronConfig fromSources(
            Map<String, String> commandLine,
            Map<String, String> environment,
            Map<String, String> configFile,
            Path userHome,
            Path workingDirectory,
            int javaMajorVersion
    ) {
        Path home = userHome == null
                ? absolutePath(System.getProperty("user.home", "."))
                : userHome.toAbsolutePath().normalize();
        Path cwd = workingDirectory == null
                ? absolutePath(System.getProperty("user.dir", "."))
                : workingDirectory.toAbsolutePath().normalize();
        return resolve(normalizeMap(commandLine), normalizeMap(environment), normalizeMap(configFile),
                home, cwd, javaMajorVersion, null);
    }

    private static NeuronConfig resolve(
            Map<String, String> commandLine,
            Map<String, String> environment,
            Map<String, String> configFile,
            Path userHome,
            Path workingDirectory,
            int javaMajorVersion,
            Path selectedConfigFile
    ) {
        Resolved<String> profileValue = pick("profile", commandLine, environment, configFile);
        RuntimeProfile profile = RuntimeProfile.parse(
                profileValue == null ? null : profileValue.value());
        ConfigSource profileSource = profileValue == null
                ? ConfigSource.SAFE_DEFAULT : profileValue.source();

        int defaultPort = profile == RuntimeProfile.TEST ? 0 : 8080;
        Resolved<Integer> port = resolveValue("port", List.of("http-port"),
                commandLine, environment, configFile, Integer::parseInt, defaultPort);

        Path safeDefaultRoot = userHome.resolve(".aios").toAbsolutePath().normalize();
        Resolved<String> rawDataRoot = pick("data-root", commandLine, environment, configFile,
                "home", "data-dir");
        Path dataRoot = rawDataRoot == null
                ? safeDefaultRoot
                : resolvePath(rawDataRoot.value(), workingDirectory);
        ConfigSource dataRootSource = rawDataRoot == null
                ? ConfigSource.SAFE_DEFAULT : rawDataRoot.source();

        Resolved<String> rawDatabasePath = pick("database-path", commandLine, environment, configFile,
                "db-path");
        Path databasePath = rawDatabasePath == null
                ? dataRoot.resolve("var").resolve("db").resolve("memory").resolve("aios-memory.sqlite3")
                : resolvePath(rawDatabasePath.value(), workingDirectory);
        ConfigSource databaseSource = rawDatabasePath == null
                ? ConfigSource.DERIVED : rawDatabasePath.source();

        String defaultBind = profile == RuntimeProfile.TEAM ? "127.0.0.1" : "127.0.0.1";
        Resolved<String> bind = resolveText("bind-address", List.of("host"),
                commandLine, environment, configFile, defaultBind);

        AuthMode defaultAuth = profile == RuntimeProfile.TEAM
                ? AuthMode.TOKEN : AuthMode.LOOPBACK_EPHEMERAL;
        Resolved<AuthMode> auth = resolveValue("auth-mode", List.of("authentication-mode"),
                commandLine, environment, configFile, AuthMode::parse, defaultAuth);

        Resolved<String> secret = resolveOptionalText("gateway-secret",
                List.of("secret", "aios-gateway-secret"), commandLine, environment, configFile);
        Resolved<String> identity = resolveOptionalText("formal-identity",
                List.of("identity", "team-identity"), commandLine, environment, configFile);

        long defaultSessionTtl = profile == RuntimeProfile.TEAM ? 3600L : 900L;
        Resolved<Long> sessionTtl = resolveValue("session-ttl-seconds",
                List.of("session-ttl", "session-ttl-seconds"),
                commandLine, environment, configFile, Long::parseLong, defaultSessionTtl);

        Resolved<Long> heartbeatSuspectAfter = resolveValue(
                "heartbeat-suspect-after-seconds",
                List.of("heartbeat-suspect-seconds", "heartbeat-suspect-after"),
                commandLine, environment, configFile, Long::parseLong, 30L);
        Resolved<Long> heartbeatOfflineAfter = resolveValue(
                "heartbeat-offline-after-seconds",
                List.of("heartbeat-offline-seconds", "heartbeat-offline-after"),
                commandLine, environment, configFile, Long::parseLong, 90L);

        Resolved<Set<String>> modules = resolveValue("experimental-modules",
                List.of("modules"), commandLine, environment, configFile,
                NeuronConfig::parseModules, Set.of());
        Resolved<String> builtinExecutorId = resolveText("local-builtin-executor-id", List.of(),
                commandLine, environment, configFile, "executor-local-builtin");
        Resolved<String> httpExecutorId = resolveText("local-http-executor-id", List.of(),
                commandLine, environment, configFile, "executor-local-http");
        Resolved<String> httpEndpoint = resolveOptionalText("local-http-adapter-endpoint", List.of(),
                commandLine, environment, configFile);
        Resolved<String> httpSecretRef = resolveText("local-http-adapter-secret-ref", List.of(),
                commandLine, environment, configFile, "AIOS_LOCAL_HTTP_ADAPTER_SECRET");
        Resolved<String> httpNodeId = resolveText("local-http-adapter-node-id", List.of(),
                commandLine, environment, configFile, "node-local-http");
        ProviderRuntimeConfig provider = ProviderRuntimeConfig.resolve(commandLine, environment,
                configFile, profile);

        Map<String, ConfigSource> sources = new LinkedHashMap<>();
        sources.put("profile", profileSource);
        sources.put("javaMajorVersion", ConfigSource.DERIVED);
        sources.put("port", port.source());
        sources.put("dataRoot", dataRootSource);
        sources.put("databasePath", databaseSource);
        sources.put("bindAddress", bind.source());
        sources.put("authMode", auth.source());
        sources.put("gatewaySecret", secret == null ? ConfigSource.SAFE_DEFAULT : secret.source());
        sources.put("formalIdentity", identity == null ? ConfigSource.SAFE_DEFAULT : identity.source());
        sources.put("sessionTtlSeconds", sessionTtl.source());
        sources.put("heartbeatSuspectAfterSeconds", heartbeatSuspectAfter.source());
        sources.put("heartbeatOfflineAfterSeconds", heartbeatOfflineAfter.source());
        sources.put("experimentalModules", modules.source());
        sources.put("localBuiltinExecutorId", builtinExecutorId.source());
        sources.put("localHttpExecutorId", httpExecutorId.source());
        sources.put("localHttpAdapterEndpoint", httpEndpoint == null
                ? ConfigSource.SAFE_DEFAULT : httpEndpoint.source());
        sources.put("localHttpAdapterSecretRef", httpSecretRef.source());
        sources.put("localHttpAdapterNodeId", httpNodeId.source());
        sources.put("providerId", provider.sourceOf("providerId"));
        sources.put("providerEndpoint", provider.sourceOf("endpoint"));
        sources.put("providerModel", provider.sourceOf("model"));
        sources.put("providerSecretRef", provider.sourceOf("secretRef"));
        sources.put("providerEnabled", provider.sourceOf("enabled"));

        Path legacyRoot = detectLegacyProjectRoot(workingDirectory);
        boolean legacyData = legacyRoot != null && hasLegacyData(legacyRoot);

        return new NeuronConfig(
                profile,
                javaMajorVersion,
                port.value(),
                dataRoot,
                databasePath,
                bind.value(),
                auth.value(),
                secret == null ? null : secret.value(),
                identity == null ? null : identity.value(),
                sessionTtl.value(),
                heartbeatSuspectAfter.value(),
                heartbeatOfflineAfter.value(),
                modules.value(),
                builtinExecutorId.value(), httpExecutorId.value(),
                httpEndpoint == null ? null : httpEndpoint.value(), httpSecretRef.value(),
                httpNodeId.value(),
                provider,
                selectedConfigFile,
                workingDirectory,
                sources,
                legacyData
        );
    }

    private static <T> Resolved<T> resolveValue(
            String key,
            List<String> aliases,
            Map<String, String> commandLine,
            Map<String, String> environment,
            Map<String, String> configFile,
            Function<String, T> parser,
            T defaultValue
    ) {
        Resolved<String> raw = pick(key, commandLine, environment, configFile,
                aliases.toArray(String[]::new));
        if (raw == null || raw.value() == null || raw.value().isBlank()) {
            return new Resolved<>(defaultValue, ConfigSource.SAFE_DEFAULT);
        }
        try {
            return new Resolved<>(parser.apply(raw.value().trim()), raw.source());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(
                    "Invalid configuration value for " + key + ": " + raw.value(), e);
        }
    }

    private static Resolved<String> resolveText(
            String key,
            List<String> aliases,
            Map<String, String> commandLine,
            Map<String, String> environment,
            Map<String, String> configFile,
            String defaultValue
    ) {
        Resolved<String> raw = pick(key, commandLine, environment, configFile,
                aliases.toArray(String[]::new));
        return raw == null || raw.value() == null || raw.value().isBlank()
                ? new Resolved<>(defaultValue, ConfigSource.SAFE_DEFAULT)
                : new Resolved<>(raw.value().trim(), raw.source());
    }

    private static Resolved<String> resolveOptionalText(
            String key,
            List<String> aliases,
            Map<String, String> commandLine,
            Map<String, String> environment,
            Map<String, String> configFile
    ) {
        Resolved<String> raw = pick(key, commandLine, environment, configFile,
                aliases.toArray(String[]::new));
        if (raw == null || raw.value() == null || raw.value().isBlank()) {
            return null;
        }
        return new Resolved<>(raw.value().trim(), raw.source());
    }

    private static Resolved<String> pick(
            String canonical,
            Map<String, String> commandLine,
            Map<String, String> environment,
            Map<String, String> configFile,
            String... aliases
    ) {
        List<String> keys = new ArrayList<>();
        keys.add(canonical);
        if (aliases != null) {
            keys.addAll(Arrays.asList(aliases));
        }

        for (String key : keys) {
            String value = commandLine.get(normalizeKey(key));
            if (value != null) {
                return new Resolved<>(value, ConfigSource.COMMAND_LINE);
            }
        }
        for (String key : keys) {
            String value = environment.get("aios-" + normalizeKey(key));
            if (value != null) {
                return new Resolved<>(value, ConfigSource.ENVIRONMENT);
            }
        }
        for (String key : keys) {
            String normalized = normalizeKey(key);
            String value = configFile.get(normalized);
            if (value == null) {
                value = configFile.get("aios-" + normalized);
            }
            if (value != null) {
                return new Resolved<>(value, ConfigSource.CONFIG_FILE);
            }
        }
        return null;
    }

    private static Map<String, String> parseCommandLine(String[] args) {
        if (args == null || args.length == 0) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || !arg.startsWith("--") || arg.length() <= 2) {
                continue;
            }
            String token = arg.substring(2);
            int equals = token.indexOf('=');
            if (equals >= 0) {
                result.put(normalizeKey(token.substring(0, equals)), token.substring(equals + 1));
            } else if (i + 1 < args.length && args[i + 1] != null && !args[i + 1].startsWith("--")) {
                result.put(normalizeKey(token), args[++i]);
            } else {
                result.put(normalizeKey(token), "true");
            }
        }
        return Map.copyOf(result);
    }

    private static Path selectConfigFile(
            Map<String, String> commandLine,
            Map<String, String> environment,
            Path workingDirectory,
            Path userHome
    ) {
        String explicit = commandLine.get("config");
        if (explicit == null) {
            explicit = environment.get("aios-config-file");
        }
        if (explicit == null) {
            explicit = System.getProperty("aios.config.file");
        }
        if (explicit != null && !explicit.isBlank()) {
            Path configured = resolvePath(explicit, workingDirectory);
            if (!Files.isRegularFile(configured)) {
                throw new IllegalStateException("Configured Neuron config file does not exist: " + configured);
            }
            return configured;
        }

        List<Path> candidates = new ArrayList<>();
        candidates.add(userHome.resolve(".aios").resolve("config.properties"));
        candidates.add(workingDirectory.resolve("config.properties"));
        // A source checkout's .env is never an implicit product configuration.
        // It may contain personal credentials and must not become a clean
        // local startup dependency merely because the process was launched
        // from the repository.  Operators can still opt in explicitly via
        // --config=... or AIOS_CONFIG_FILE.
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static Map<String, String> readConfigFile(Path file) {
        if (file == null) {
            return Map.of();
        }
        try {
            Map<String, String> values = new LinkedHashMap<>();
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) {
                    continue;
                }
                int separator = trimmed.indexOf('=');
                if (separator <= 0) {
                    separator = trimmed.indexOf(':');
                }
                if (separator > 0) {
                    values.put(trimmed.substring(0, separator).trim(),
                            trimmed.substring(separator + 1).trim());
                }
            }
            return normalizeMap(values);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read Neuron config file: " + file, e);
        }
    }

    private static Set<String> parseModules(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> modules = new LinkedHashSet<>();
        for (String value : raw.split("[,;]")) {
            String module = value.trim().toLowerCase(Locale.ROOT);
            if (!module.isBlank()) {
                modules.add(module);
            }
        }
        return Set.copyOf(modules);
    }

    private static Map<String, String> normalizeMap(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            normalized.put(normalizeKey(entry.getKey()), entry.getValue());
        }
        return Collections.unmodifiableMap(normalized);
    }

    private static String normalizeKey(String raw) {
        String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        while (key.startsWith("--")) {
            key = key.substring(2);
        }
        return key.replace('_', '-').replace('.', '-');
    }

    private static Path resolvePath(String raw, Path base) {
        Path path = Path.of(requireText(raw, "path"));
        return (path.isAbsolute() ? path : base.resolve(path)).toAbsolutePath().normalize();
    }

    private static Path absolutePath(String raw) {
        return Path.of(raw).toAbsolutePath().normalize();
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " cannot be blank");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Path detectLegacyProjectRoot(Path workingDirectory) {
        if (Files.isRegularFile(workingDirectory.resolve("pom.xml"))) {
            return workingDirectory;
        }
        Path parent = workingDirectory.getParent();
        if (parent != null && Files.isRegularFile(parent.resolve("pom.xml"))) {
            return parent;
        }
        return null;
    }

    private static boolean hasLegacyData(Path root) {
        return Files.exists(root.resolve(".aios"))
                || Files.exists(root.resolve("workspaces"))
                || Files.exists(root.resolve("continuations.json"))
                || Files.exists(root.resolve("data"));
    }

    public RuntimeProfile profile() {
        return profile;
    }

    public int javaMajorVersion() {
        return javaMajorVersion;
    }

    public int port() {
        return port;
    }

    public Path dataRoot() {
        return dataRoot;
    }

    public Path databasePath() {
        return databasePath;
    }

    public String bindAddress() {
        return bindAddress;
    }

    public AuthMode authMode() {
        return authMode;
    }

    /**
     * 仅供已授权的认证适配器读取；诊断和 toString 永远不会调用此值。
     */
    public String gatewaySecret() {
        return gatewaySecret;
    }

    public boolean hasGatewaySecret() {
        return gatewaySecret != null && !gatewaySecret.isBlank();
    }

    public String formalIdentity() {
        return formalIdentity;
    }

    public long sessionTtlSeconds() {
        return sessionTtlSeconds;
    }

    public long heartbeatSuspectAfterSeconds() {
        return heartbeatSuspectAfterSeconds;
    }

    public long heartbeatOfflineAfterSeconds() {
        return heartbeatOfflineAfterSeconds;
    }

    /**
     * Creates the immutable monitor window from the already-loaded config.
     * StartupValidator must run before this method so malformed values fail
     * before the server opens a port or database connection.
     */
    public HeartbeatWindow heartbeatWindow() {
        return new HeartbeatWindow(Duration.ofSeconds(heartbeatSuspectAfterSeconds),
                Duration.ofSeconds(heartbeatOfflineAfterSeconds));
    }

    public Set<String> experimentalModules() {
        return experimentalModules;
    }

    public String localBuiltinExecutorId() {
        return localBuiltinExecutorId;
    }

    public String localHttpExecutorId() {
        return localHttpExecutorId;
    }

    /** Null means the HTTP reference adapter is intentionally not mounted. */
    public String localHttpAdapterEndpoint() {
        return localHttpAdapterEndpoint;
    }

    /** Only a SecretRef name is retained here; the secret value is resolved at I/O time. */
    public String localHttpAdapterSecretRef() {
        return localHttpAdapterSecretRef;
    }

    public String localHttpAdapterNodeId() {
        return localHttpAdapterNodeId;
    }

    /** Immutable non-secret outbound Provider configuration. */
    public ProviderRuntimeConfig provider() {
        return provider;
    }

    public Path configFile() {
        return configFile;
    }

    public Path workingDirectory() {
        return workingDirectory;
    }

    public boolean legacySourceRootDataDetected() {
        return legacySourceRootDataDetected;
    }

    public ConfigSource sourceOf(String key) {
        return sources.getOrDefault(key, ConfigSource.SAFE_DEFAULT);
    }

    public Map<String, ConfigSource> sources() {
        return sources;
    }

    @Override
    public String toString() {
        return StartupValidator.diagnostics(this);
    }
}
